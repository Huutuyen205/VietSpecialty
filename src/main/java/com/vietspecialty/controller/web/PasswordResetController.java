package com.vietspecialty.controller.web;

import com.vietspecialty.exception.BusinessException;
import com.vietspecialty.security.SecurityUtils;
import com.vietspecialty.service.PasswordResetService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

@Controller
@RequiredArgsConstructor
public class PasswordResetController {

    private static final int MAX_REQUESTS_PER_IP_PER_HOUR = 10;

    private final PasswordResetService passwordResetService;

    /** Giới hạn đơn giản theo IP (bộ nhớ); vẫn trả cùng một phản hồi để không lộ thông tin. */
    private final ConcurrentHashMap<String, Deque<Instant>> ipRequests = new ConcurrentHashMap<>();

    @GetMapping("/forgot-password")
    public String forgotPage(@RequestParam(value = "sent", required = false) String sent, Model model) {
        if (SecurityUtils.isAuthenticated()) {
            return "redirect:/";
        }
        model.addAttribute("sent", sent != null);
        return "auth/forgot-password";
    }

    @PostMapping("/forgot-password")
    public String handleForgot(@RequestParam(value = "email", required = false) String email, HttpServletRequest request) {
        if (!ipLimited(request.getRemoteAddr())) {
            passwordResetService.requestReset(email);
        }
        // Luôn cùng một phản hồi dù email có tồn tại hay không
        return "redirect:/forgot-password?sent=1";
    }

    @GetMapping("/reset-password")
    public String resetPage(@RequestParam(value = "token", required = false) String token, Model model) {
        if (SecurityUtils.isAuthenticated()) {
            return "redirect:/";
        }
        boolean usable = passwordResetService.isTokenUsable(token);
        model.addAttribute("tokenUsable", usable);
        model.addAttribute("token", usable ? token : "");
        if (!usable) {
            model.addAttribute("errorMessage", PasswordResetService.INVALID_LINK_MESSAGE);
        }
        return "auth/reset-password";
    }

    @PostMapping("/reset-password")
    public String handleReset(@RequestParam(value = "token", required = false) String token,
                              @RequestParam(value = "password", required = false) String password,
                              @RequestParam(value = "confirmPassword", required = false) String confirmPassword,
                              Model model) {
        try {
            passwordResetService.resetPassword(token, password, confirmPassword);
        } catch (BusinessException ex) {
            boolean usable = passwordResetService.isTokenUsable(token);
            model.addAttribute("tokenUsable", usable);
            model.addAttribute("token", usable ? token : "");
            model.addAttribute("errorMessage", ex.getMessage());
            return "auth/reset-password";
        }
        return "redirect:/login?reset=1";
    }

    private boolean ipLimited(String ip) {
        Deque<Instant> q = ipRequests.computeIfAbsent(ip == null ? "unknown" : ip, k -> new ArrayDeque<>());
        Instant cutoff = Instant.now().minusSeconds(3600);
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst().isBefore(cutoff)) {
                q.pollFirst();
            }
            if (q.size() >= MAX_REQUESTS_PER_IP_PER_HOUR) {
                return true;
            }
            q.addLast(Instant.now());
            return false;
        }
    }
}
