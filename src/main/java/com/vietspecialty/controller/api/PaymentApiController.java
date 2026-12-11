package com.vietspecialty.controller.api;

import com.vietspecialty.service.VnpayService;
import com.vietspecialty.util.VnpaySigner;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/payment/vnpay")
@RequiredArgsConstructor
public class PaymentApiController {

    private final VnpayService vnpayService;

    @GetMapping("/ipn")
    public ResponseEntity<Map<String, String>> vnpayIpn(HttpServletRequest request) {
        Map<String, String> params = VnpaySigner.extractParams(request);

        Map<String, String> response = vnpayService.processIpn(params);
        return ResponseEntity.ok(response);
    }
}

