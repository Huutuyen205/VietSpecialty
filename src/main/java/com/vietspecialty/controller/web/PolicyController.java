package com.vietspecialty.controller.web;

import com.vietspecialty.config.AppProperties;
import com.vietspecialty.domain.enums.GiftWrapType;
import com.vietspecialty.util.MoneyUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.math.BigDecimal;

@Controller
@RequestMapping("/policies")
@RequiredArgsConstructor
public class PolicyController {

    private final AppProperties appProperties;

    @GetMapping("/return-and-inspection")
    public String returnAndInspectionPolicy(Model model) {
        populateCommonPolicyAttributes(model);
        model.addAttribute("pageTitle", "Chính sách kiểm hàng & Đổi trả — VietSpecialty");
        return "web/policies/return-and-inspection";
    }

    @GetMapping("/packaging-standards")
    public String packagingStandardsPolicy(Model model) {
        populateCommonPolicyAttributes(model);
        model.addAttribute("pageTitle", "Quy chuẩn đóng gói đặc sản — VietSpecialty");
        return "web/policies/packaging-standards";
    }

    private void populateCommonPolicyAttributes(Model model) {
        AppProperties.Shipping shipping = appProperties.getShipping();
        BigDecimal standardFee = (shipping != null && shipping.getStandardFee() != null)
                ? shipping.getStandardFee() : BigDecimal.valueOf(30_000L);
        BigDecimal expressFee = (shipping != null && shipping.getExpressFee() != null)
                ? shipping.getExpressFee() : BigDecimal.valueOf(50_000L);
        BigDecimal freeThreshold = (shipping != null && shipping.getFreeStandardThreshold() != null)
                ? shipping.getFreeStandardThreshold() : BigDecimal.valueOf(500_000L);

        AppProperties.Order orderCfg = appProperties.getOrder();
        int paymentTimeoutMinutes = orderCfg != null ? orderCfg.getPaymentTimeoutMinutes() : 15;
        int autoDeliverDays = orderCfg != null ? orderCfg.getAutoDeliverDays() : 7;

        model.addAttribute("standardShippingFee", MoneyUtils.formatVnd(standardFee));
        model.addAttribute("expressShippingFee", MoneyUtils.formatVnd(expressFee));
        model.addAttribute("freeShippingThreshold", MoneyUtils.formatVnd(freeThreshold));
        model.addAttribute("bambooGiftFee", MoneyUtils.formatVnd(GiftWrapType.BAMBOO_PREMIUM.getFee()));
        model.addAttribute("paymentTimeoutMinutes", paymentTimeoutMinutes);
        model.addAttribute("autoDeliverDays", autoDeliverDays);
    }
}
