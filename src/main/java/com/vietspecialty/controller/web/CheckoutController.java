package com.vietspecialty.controller.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vietspecialty.config.AppProperties;
import com.vietspecialty.domain.entity.OrderGroup;
import com.vietspecialty.domain.enums.PaymentMethod;
import com.vietspecialty.dto.request.CheckoutFormRequest;
import com.vietspecialty.dto.request.ShopPackageGiftRequest;
import com.vietspecialty.dto.response.AddressResponse;
import com.vietspecialty.dto.response.CheckoutPreviewResponse;
import com.vietspecialty.dto.response.OrderGroupSummaryResponse;
import com.vietspecialty.exception.BusinessException;
import com.vietspecialty.security.CurrentUser;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.AddressService;
import com.vietspecialty.service.OrderService;
import com.vietspecialty.service.VnpayService;
import com.vietspecialty.service.VoucherService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Slf4j
@Controller
@RequiredArgsConstructor
public class CheckoutController {

    private final OrderService orderService;
    private final AddressService addressService;
    private final VoucherService voucherService;
    private final VnpayService vnpayService;
    private final ObjectMapper objectMapper;
    private final AppProperties appProperties;

    @GetMapping("/checkout")
    @SuppressWarnings("unchecked")
    public String checkoutPage(
            @CurrentUser CustomUserDetails userDetails,
            @RequestParam(required = false) String shippingMethod,
            @RequestParam(required = false) String systemVoucherCode,
            @RequestParam Map<String, String> allParams,
            Model model
    ) {
        if (userDetails == null) {
            return "redirect:/login?redirect=/checkout";
        }

        try {
            Map<String, Object> modelMap = model.asMap();

            String effectiveShippingMethod = "STANDARD";
            if (shippingMethod != null && !shippingMethod.isBlank()) {
                effectiveShippingMethod = shippingMethod.trim().toUpperCase(Locale.ROOT);
            } else if (modelMap.get("preservedShippingMethod") instanceof String preservedShip && !preservedShip.isBlank()) {
                effectiveShippingMethod = preservedShip.trim().toUpperCase(Locale.ROOT);
            }

            String candidateSystemVoucher = systemVoucherCode;
            if ((allParams == null || !allParams.containsKey("systemVoucherCode"))
                    && modelMap.get("preservedSystemVoucher") instanceof String preservedSys) {
                candidateSystemVoucher = preservedSys;
            }

            Map<Long, String> candidateShopVouchers = new LinkedHashMap<>();
            if (modelMap.get("preservedShopVouchers") instanceof Map<?, ?> preservedMap) {
                for (Map.Entry<?, ?> entry : preservedMap.entrySet()) {
                    Long sid = parseShopId(entry.getKey());
                    String val = entry.getValue() != null ? entry.getValue().toString().trim() : "";
                    if (sid != null && !val.isEmpty()) {
                        candidateShopVouchers.put(sid, val);
                    }
                }
            }
            if (allParams != null) {
                for (Map.Entry<String, String> entry : allParams.entrySet()) {
                    String key = entry.getKey();
                    String val = entry.getValue();
                    if (key != null && key.startsWith("shopVoucher_")) {
                        Long shopId = parseShopId(key.substring("shopVoucher_".length()));
                        if (shopId != null) {
                            if (val != null && !val.isBlank()) {
                                candidateShopVouchers.put(shopId, val.trim());
                            } else {
                                candidateShopVouchers.remove(shopId);
                            }
                        }
                    }
                }
            }

            CheckoutPreviewResponse preview = orderService.previewCheckout(
                    userDetails.getId(), effectiveShippingMethod, candidateSystemVoucher, candidateShopVouchers
            );

            // Kiểm tra mã toàn sàn: chỉ giữ lại mã hợp lệ, không mang mã sai sang bước đặt hàng
            String validSystemVoucher = null;
            if (candidateSystemVoucher != null && !candidateSystemVoucher.isBlank()) {
                String trimmedSys = candidateSystemVoucher.trim();
                try {
                    voucherService.validateAndGetVoucher(trimmedSys, null, preview.subtotal(), userDetails.getId());
                    validSystemVoucher = trimmedSys.toUpperCase(Locale.ROOT);
                    model.addAttribute("voucherSuccessMessage", "Đã áp dụng mã ưu đãi sàn: " + validSystemVoucher);
                } catch (BusinessException vex) {
                    model.addAttribute("voucherErrorMessage", formatVoucherErrorWithCode(trimmedSys, vex.getMessage()));
                }
            }

            // Kiểm tra từng mã voucher shop ngay khi bấm "Áp dụng": báo lỗi cạnh đúng hộp shop và loại bỏ mã sai
            Map<Long, String> validShopVouchers = new LinkedHashMap<>();
            Map<Long, String> shopVoucherErrors = new LinkedHashMap<>();
            Map<Long, String> shopVoucherSuccesses = new LinkedHashMap<>();
            if (preview.shopGroups() != null) {
                for (CheckoutPreviewResponse.ShopCheckoutGroupResponse sg : preview.shopGroups()) {
                    String candidateCode = candidateShopVouchers.get(sg.shopId());
                    if (candidateCode != null && !candidateCode.isBlank()) {
                        String trimmedCode = candidateCode.trim();
                        try {
                            voucherService.validateAndGetVoucher(trimmedCode, sg.shopId(), sg.goodsTotal(), userDetails.getId());
                            String upperCode = trimmedCode.toUpperCase(Locale.ROOT);
                            validShopVouchers.put(sg.shopId(), upperCode);
                            shopVoucherSuccesses.put(sg.shopId(), "Đã áp dụng mã ưu đãi shop: " + upperCode);
                        } catch (BusinessException vex) {
                            shopVoucherErrors.put(sg.shopId(), formatVoucherErrorWithCode(trimmedCode, vex.getMessage()));
                        }
                    }
                }
            }

            List<AddressResponse> userAddresses = addressService.getUserAddresses(userDetails.getId());

            Long selectedAddressId = preview.selectedAddress() != null ? preview.selectedAddress().id() : null;
            if (modelMap.get("preservedAddressId") instanceof Long preservedAddrId) {
                boolean ownsAddress = userAddresses.stream().anyMatch(a -> a.id().equals(preservedAddrId));
                if (ownsAddress) {
                    selectedAddressId = preservedAddrId;
                }
            }

            String selectedPaymentMethod = "VNPAY";
            if (modelMap.get("preservedPaymentMethod") instanceof String preservedPay
                    && ("COD".equalsIgnoreCase(preservedPay) || "VNPAY".equalsIgnoreCase(preservedPay))) {
                selectedPaymentMethod = preservedPay.toUpperCase(Locale.ROOT);
            }

            String checkoutNote = "";
            if (modelMap.get("preservedNote") instanceof String preservedNote) {
                checkoutNote = preservedNote;
            }

            Map<Long, ShopPackageGiftRequest> preservedGifts = new LinkedHashMap<>();
            if (modelMap.get("preservedShopGifts") instanceof Map<?, ?> rawGifts) {
                for (Map.Entry<?, ?> entry : rawGifts.entrySet()) {
                    Long sid = parseShopId(entry.getKey());
                    if (sid != null && entry.getValue() instanceof ShopPackageGiftRequest giftReq) {
                        preservedGifts.put(sid, giftReq);
                    }
                }
            }
            String preservedGiftsJson = "";
            if (!preservedGifts.isEmpty()) {
                try {
                    preservedGiftsJson = objectMapper.writeValueAsString(preservedGifts);
                } catch (JsonProcessingException ignored) {
                }
            }

            boolean hasPreservedFormState = modelMap.containsKey("preservedAddressId")
                    || modelMap.containsKey("preservedPaymentMethod")
                    || modelMap.containsKey("preservedNote")
                    || !preservedGifts.isEmpty();

            model.addAttribute("preview", preview);
            model.addAttribute("addresses", userAddresses);
            model.addAttribute("systemVouchers", voucherService.getAvailableSystemVouchers());
            model.addAttribute("selectedShippingMethod", effectiveShippingMethod);
            model.addAttribute("selectedSystemVoucher", validSystemVoucher);
            model.addAttribute("selectedShopVouchers", validShopVouchers);
            model.addAttribute("shopVoucherErrors", shopVoucherErrors);
            model.addAttribute("shopVoucherSuccesses", shopVoucherSuccesses);
            model.addAttribute("selectedAddressId", selectedAddressId);
            model.addAttribute("selectedPaymentMethod", selectedPaymentMethod);
            model.addAttribute("checkoutNote", checkoutNote);
            model.addAttribute("preservedShopGifts", preservedGifts);
            model.addAttribute("preservedShopGiftsJson", preservedGiftsJson);
            model.addAttribute("hasPreservedFormState", hasPreservedFormState);
            model.addAttribute("localSandboxEnabled", appProperties.getVnpay().isLocalSandboxEnabled());

            return "web/checkout";
        } catch (BusinessException e) {
            log.warn("Cannot checkout: {}", e.getMessage());
            return "redirect:/cart";
        }
    }

    @PostMapping("/checkout/place-order")
    public String placeOrder(
            @CurrentUser CustomUserDetails userDetails,
            @Valid @ModelAttribute CheckoutFormRequest request,
            BindingResult bindingResult,
            @RequestParam(value = "sandboxGateway", defaultValue = "false") boolean sandboxGateway,
            HttpServletRequest servletRequest,
            RedirectAttributes redirectAttributes
    ) {
        if (userDetails == null) {
            return "redirect:/login?redirect=/checkout";
        }

        if (bindingResult.hasErrors()) {
            String message = bindingResult.getFieldErrors().stream()
                    .filter(fe -> !fe.isBindingFailure())
                    .filter(fe -> fe.getCodes() == null || Arrays.stream(fe.getCodes())
                            .noneMatch(code -> code != null && code.startsWith("typeMismatch")))
                    .map(FieldError::getDefaultMessage)
                    .filter(m -> m != null && !m.isBlank())
                    .findFirst()
                    .orElse("Vui lòng kiểm tra lại thông tin đặt hàng (địa chỉ, hình thức thanh toán hoặc thông tin quà biếu).");
            preserveCheckoutDraftOnRedirect(request, redirectAttributes);
            redirectAttributes.addFlashAttribute("errorMessage", message);
            return "redirect:/checkout";
        }

        String clientIp = servletRequest.getHeader("X-Forwarded-For");
        if (clientIp == null || clientIp.isBlank()) {
            clientIp = servletRequest.getRemoteAddr();
        }

        try {
            OrderGroup orderGroup = orderService.placeOrder(userDetails.getId(), request, clientIp);

            // Nếu thanh toán VNPay -> chuyển sang cổng Sandbox QR nội bộ khi đặt từ trình duyệt hoặc có sandboxGateway=true
            if (orderGroup.getPaymentMethod() == PaymentMethod.VNPAY) {
                String acceptHeader = servletRequest.getHeader("Accept");
                boolean isBrowserForm = acceptHeader != null && acceptHeader.contains("text/html");
                if (appProperties.getVnpay().isLocalSandboxEnabled() && (sandboxGateway || isBrowserForm)) {
                    return "redirect:/payment/vnpay/sandbox?groupCode=" + orderGroup.getCode();
                }
                String paymentUrl = vnpayService.createPaymentUrl(orderGroup, clientIp);
                return "redirect:" + paymentUrl;
            }

            // Thanh toán COD -> Đến trang thành công
            return "redirect:/checkout/success?groupCode=" + orderGroup.getCode();

        } catch (BusinessException e) {
            log.error("Place order failed: {}", e.getMessage());
            preserveCheckoutDraftOnRedirect(request, redirectAttributes);
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
            return "redirect:/checkout";
        }
    }

    @GetMapping({"/checkout/success", "/orders/success"})
    public String orderSuccess(
            @CurrentUser CustomUserDetails userDetails,
            @RequestParam String groupCode,
            Model model
    ) {
        if (userDetails == null) {
            return "redirect:/login";
        }

        OrderGroupSummaryResponse summary = orderService.getOrderGroupSummary(groupCode, userDetails.getId());
        model.addAttribute("summary", summary);

        return "web/order-success";
    }

    private static void preserveCheckoutDraftOnRedirect(CheckoutFormRequest request, RedirectAttributes redirectAttributes) {
        if (request == null) {
            return;
        }
        if (request.addressId() != null) {
            redirectAttributes.addFlashAttribute("preservedAddressId", request.addressId());
        }
        if (request.paymentMethod() != null && !request.paymentMethod().isBlank()) {
            redirectAttributes.addFlashAttribute("preservedPaymentMethod", request.paymentMethod());
        }
        if (request.shippingMethod() != null && !request.shippingMethod().isBlank()) {
            redirectAttributes.addFlashAttribute("preservedShippingMethod", request.shippingMethod());
        }
        if (request.note() != null) {
            redirectAttributes.addFlashAttribute("preservedNote", request.note());
        }
        if (request.systemVoucherCode() != null && !request.systemVoucherCode().isBlank()) {
            redirectAttributes.addFlashAttribute("preservedSystemVoucher", request.systemVoucherCode());
        }
        if (request.shopVoucherCodes() != null && !request.shopVoucherCodes().isEmpty()) {
            redirectAttributes.addFlashAttribute("preservedShopVouchers", request.shopVoucherCodes());
        }
        if (request.shopGifts() != null && !request.shopGifts().isEmpty()) {
            redirectAttributes.addFlashAttribute("preservedShopGifts", request.shopGifts());
        }
    }

    private static Long parseShopId(Object raw) {
        if (raw instanceof Long l) {
            return l;
        }
        if (raw instanceof Number n) {
            return n.longValue();
        }
        if (raw != null) {
            try {
                return Long.parseLong(raw.toString().trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    private static String formatVoucherErrorWithCode(String rawCode, String rawMessage) {
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT);
        String msg = (rawMessage == null || rawMessage.isBlank()) ? "Mã giảm giá không hợp lệ" : rawMessage;
        if (code.isEmpty() || msg.toUpperCase(Locale.ROOT).contains(code)) {
            return msg;
        }
        return "Mã \"" + code + "\": " + msg;
    }
}
