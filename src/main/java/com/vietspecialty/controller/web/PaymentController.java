package com.vietspecialty.controller.web;

import com.vietspecialty.config.AppProperties;
import com.vietspecialty.domain.entity.OrderGroup;
import com.vietspecialty.domain.enums.OrderGroupPaymentStatus;
import com.vietspecialty.domain.enums.PaymentMethod;
import com.vietspecialty.dto.response.OrderGroupSummaryResponse;
import com.vietspecialty.exception.BusinessException;
import com.vietspecialty.exception.ErrorCode;
import com.vietspecialty.repository.OrderGroupRepository;
import com.vietspecialty.security.CurrentUser;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.OrderService;
import com.vietspecialty.service.VnpayService;
import com.vietspecialty.util.VnpaySigner;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@Controller
@RequestMapping("/payment/vnpay")
@RequiredArgsConstructor
public class PaymentController {

    private static final Map<String, String> BANK_LABELS = Map.ofEntries(
            Map.entry("VCB", "Vietcombank (VCB)"),
            Map.entry("MB", "MB Bank (MB)"),
            Map.entry("TCB", "Techcombank (TCB)"),
            Map.entry("BIDV", "BIDV"),
            Map.entry("ICB", "VietinBank (ICB)"),
            Map.entry("ACB", "ACB"),
            Map.entry("VPB", "VPBank (VPB)"),
            Map.entry("TPB", "TPBank (TPB)"),
            Map.entry("VBA", "Agribank (VBA)"),
            Map.entry("STB", "Sacombank (STB)"),
            Map.entry("OCB", "OCB"),
            Map.entry("HDB", "HDBank (HDB)"),
            Map.entry("VIB", "VIB"),
            Map.entry("SHB", "SHB"),
            Map.entry("MSB", "MSB")
    );

    private static final DateTimeFormatter VNP_PAYDATE_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final VnpayService vnpayService;
    private final OrderGroupRepository orderGroupRepository;
    private final OrderService orderService;
    private final AppProperties appProperties;

    @GetMapping("/sandbox")
    public String sandboxGateway(
            @CurrentUser CustomUserDetails userDetails,
            @RequestParam String groupCode,
            Model model
    ) {
        if (userDetails == null) {
            return "redirect:/login";
        }
        if (groupCode == null || groupCode.isBlank()) {
            return "redirect:/orders";
        }

        OrderGroup orderGroup = orderGroupRepository.findByCode(groupCode.trim())
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_GROUP_NOT_FOUND));

        if (!orderGroup.getUser().getId().equals(userDetails.getId())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Bạn không có quyền truy cập giao dịch này");
        }
        if (orderGroup.getPaymentStatus() == OrderGroupPaymentStatus.PAID) {
            return "redirect:/checkout/success?groupCode=" + orderGroup.getCode();
        }
        if (orderGroup.getPaymentMethod() != PaymentMethod.VNPAY
                || orderGroup.getPaymentStatus() == OrderGroupPaymentStatus.EXPIRED) {
            return "redirect:/orders";
        }

        OrderGroupSummaryResponse summary = orderService.getOrderGroupSummary(orderGroup.getCode(), userDetails.getId());
        AppProperties.Vnpay vnpay = appProperties.getVnpay();

        long amountVnd = orderGroup.getGrandTotal() != null ? orderGroup.getGrandTotal().longValue() : 0L;
        String transferContent = "VietSpecialty " + orderGroup.getCode();
        String bankCode = sanitizeBankCode(vnpay.getQrBankCode(), "");
        String accountNo = vnpay.getQrAccountNo() != null
                ? vnpay.getQrAccountNo().replaceAll("[^A-Za-z0-9]", "")
                : "";
        String accountName = vnpay.getQrAccountName() != null
                ? vnpay.getQrAccountName().trim().toUpperCase()
                : "";
        String template = (vnpay.getQrTemplate() != null && !vnpay.getQrTemplate().isBlank())
                ? vnpay.getQrTemplate().trim()
                : "compact2";

        boolean qrConfigured = !bankCode.isBlank() && accountNo.length() >= 4;
        String qrImageUrl = qrConfigured
                ? buildVietQrUrl(bankCode, accountNo, template, amountVnd, transferContent, accountName)
                : "";
        String bankDisplayName = BANK_LABELS.getOrDefault(bankCode, bankCode);

        model.addAttribute("summary", summary);
        model.addAttribute("amountVnd", amountVnd);
        model.addAttribute("transferContent", transferContent);
        model.addAttribute("paymentExpiresAt", orderGroup.getPaymentExpiresAt());
        model.addAttribute("bankCode", bankCode);
        model.addAttribute("bankDisplayName", bankDisplayName);
        model.addAttribute("accountNo", accountNo);
        model.addAttribute("accountName", accountName);
        model.addAttribute("qrImageUrl", qrImageUrl);
        model.addAttribute("qrConfigured", qrConfigured);

        return "web/vnpay-sandbox";
    }

    @PostMapping("/sandbox/complete")
    public String completeSandboxPayment(
            @CurrentUser CustomUserDetails userDetails,
            @RequestParam String groupCode,
            @RequestParam(defaultValue = "SUCCESS") String action
    ) {
        if (userDetails == null) {
            return "redirect:/login";
        }
        OrderGroup orderGroup = orderGroupRepository.findByCode(groupCode != null ? groupCode.trim() : "")
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_GROUP_NOT_FOUND));

        if (!orderGroup.getUser().getId().equals(userDetails.getId())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Bạn không có quyền thao tác trên giao dịch này");
        }
        if (orderGroup.getPaymentMethod() != PaymentMethod.VNPAY) {
            return "redirect:/orders";
        }

        // Tài khoản/ngân hàng chỉ lấy cố định từ cấu hình server, không nhận giá trị chỉnh sửa từ client
        String serverBankCode = sanitizeBankCode(appProperties.getVnpay().getQrBankCode(), "VIETQR");

        boolean isSuccess = "SUCCESS".equalsIgnoreCase(action);
        long expectedAmount = orderGroup.getGrandTotal().multiply(BigDecimal.valueOf(100)).longValue();
        String txNo = String.valueOf(10000000L + (Math.abs(System.nanoTime()) % 89999999L));
        String payDate = ZonedDateTime.now(VN_ZONE).format(VNP_PAYDATE_FMT);

        Map<String, String> params = new HashMap<>();
        params.put("vnp_TxnRef", orderGroup.getCode());
        params.put("vnp_Amount", String.valueOf(expectedAmount));
        params.put("vnp_ResponseCode", isSuccess ? "00" : "24");
        params.put("vnp_TransactionNo", txNo);
        params.put("vnp_BankCode", serverBankCode);
        params.put("vnp_PayDate", payDate);

        String hashData = VnpaySigner.buildHashData(params);
        String secureHash = VnpaySigner.hmacSHA512(appProperties.getVnpay().getHashSecret(), hashData);

        log.info("Sandbox payment completed: groupCode={}, action={}, bankCode={}, responseCode={}",
                orderGroup.getCode(), action, serverBankCode, params.get("vnp_ResponseCode"));

        return "redirect:/payment/vnpay/return?" + VnpaySigner.buildQueryString(params) + "&vnp_SecureHash=" + secureHash;
    }

    private static String sanitizeBankCode(String raw, String fallback) {
        String cleaned = raw != null ? raw.replaceAll("[^A-Za-z0-9]", "").toUpperCase() : "";
        if (cleaned.isBlank()) {
            return fallback;
        }
        return cleaned.length() > 16 ? cleaned.substring(0, 16) : cleaned;
    }

    private static String buildVietQrUrl(
            String bankCode, String accountNo, String template, long amountVnd, String addInfo, String accountName
    ) {
        StringBuilder url = new StringBuilder("https://img.vietqr.io/image/")
                .append(URLEncoder.encode(bankCode, StandardCharsets.UTF_8)).append('-')
                .append(URLEncoder.encode(accountNo, StandardCharsets.UTF_8)).append('-')
                .append(URLEncoder.encode(template, StandardCharsets.UTF_8)).append(".png")
                .append("?amount=").append(amountVnd)
                .append("&addInfo=").append(URLEncoder.encode(addInfo, StandardCharsets.UTF_8));
        if (accountName != null && !accountName.isBlank()) {
            url.append("&accountName=").append(URLEncoder.encode(accountName, StandardCharsets.UTF_8));
        }
        return url.toString();
    }

    @GetMapping("/return")
    public String vnpayReturn(HttpServletRequest request, Model model) {
        Map<String, String> params = VnpaySigner.extractParams(request);

        String groupCode = params.get("vnp_TxnRef");
        try {
            boolean success = vnpayService.processReturn(params);
            if (success) {
                return "redirect:/checkout/success?groupCode=" + groupCode;
            } else {
                model.addAttribute("groupCode", groupCode);
                model.addAttribute("responseCode", params.get("vnp_ResponseCode"));
                return "web/payment-failed";
            }
        } catch (Exception e) {
            log.error("Error processing VNPay return", e);
            model.addAttribute("groupCode", groupCode);
            model.addAttribute("errorMessage", e.getMessage());
            return "web/payment-failed";
        }
    }
}

