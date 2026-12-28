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
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

@Controller
@RequiredArgsConstructor
public class PasswordResetController {

    private static final int MAX_REQUESTS_PER_IP_PER_HOUR = 10;
    private static final int MAX_TRACKED_IPS = 20_000;
    private static final String CODE_IP_LIMIT_MESSAGE =
            "Bạn đã thử mã xác nhận quá nhiều lần từ địa chỉ mạng này. Vui lòng đợi ít phút rồi thử lại.";

    private final PasswordResetService passwordResetService;

    /** Giới hạn theo IP cho yêu cầu gửi email quên mật khẩu. */
    private final ConcurrentHashMap<String, Deque<Instant>> ipRequests = new ConcurrentHashMap<>();

    /** Giới hạn theo IP riêng biệt cho lượt gửi mã xác nhận 6 chữ số. */
    private final ConcurrentHashMap<String, Deque<Instant>> ipCodeAttempts = new ConcurrentHashMap<>();

    @GetMapping("/forgot-password")
    public String forgotPage(@RequestParam(value = "sent", required = false) String sent, Model model) {
        if (SecurityUtils.isAuthenticated()) {
            return "redirect:/";
        }
        populateForgotModel(model, sent != null);
        if (!model.containsAttribute("resetEmail")) {
            model.addAttribute("resetEmail", "");
        }
        return "auth/forgot-password";
    }

    @PostMapping("/forgot-password")
    public String handleForgot(@RequestParam(value = "email", required = false) String email,
                               HttpServletRequest request,
                               RedirectAttributes redirectAttributes) {
        if (!isRateLimited(ipRequests, request.getRemoteAddr(), MAX_REQUESTS_PER_IP_PER_HOUR)) {
            passwordResetService.requestReset(email);
        }
        String safeEmail = sanitizeEmailForView(email);
        if (!safeEmail.isEmpty()) {
            redirectAttributes.addFlashAttribute("resetEmail", safeEmail);
        }
        // Luôn chuyển hướng tới cùng URL dù email có tồn tại hay không (không gắn email lên URL)
        return "redirect:/forgot-password?sent=1";
    }

    @GetMapping("/reset-password/code")
    public String codeResetGetFallback() {
        if (SecurityUtils.isAuthenticated()) {
            return "redirect:/";
        }
        return "redirect:/forgot-password?sent=1";
    }

    @PostMapping("/reset-password/code")
    public String handleResetWithCode(@RequestParam(value = "email", required = false) String email,
                                      @RequestParam(value = "code", required = false) String code,
                                      @RequestParam(value = "password", required = false) String password,
                                      @RequestParam(value = "confirmPassword", required = false) String confirmPassword,
                                      HttpServletRequest request,
                                      Model model) {
        String safeEmail = sanitizeEmailForView(email);
        if (isRateLimited(ipCodeAttempts, request.getRemoteAddr(), passwordResetService.maxCodeAttemptsPerIpPerHour())) {
            populateForgotModel(model, true);
            model.addAttribute("resetEmail", safeEmail);
            model.addAttribute("errorMessage", CODE_IP_LIMIT_MESSAGE);
            return "auth/forgot-password";
        }
        try {
            passwordResetService.resetPasswordWithCode(email, code, password, confirmPassword);
        } catch (BusinessException ex) {
            populateForgotModel(model, true);
            model.addAttribute("resetEmail", safeEmail);
            model.addAttribute("errorMessage", ex.getMessage());
            return "auth/forgot-password";
        }
        return "redirect:/login?reset=1";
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

    private void populateForgotModel(Model model, boolean sent) {
        model.addAttribute("sent", sent);
        model.addAttribute("mailConfigured", passwordResetService.isMailConfigured());
        model.addAttribute("tokenTtlMinutes", passwordResetService.tokenTtlMinutes());
        model.addAttribute("codeTtlMinutes", passwordResetService.codeTtlMinutes());
    }

    private static String sanitizeEmailForView(String email) {
        if (email == null) {
            return "";
        }
        String trimmed = email.trim();
        return trimmed.length() <= 150 ? trimmed : trimmed.substring(0, 150);
    }

    private static boolean isRateLimited(ConcurrentHashMap<String, Deque<Instant>> bucket, String ip, int maxPerHour) {
        String key = (ip == null || ip.isBlank()) ? "unknown" : ip;
        Instant now = Instant.now();
        Instant cutoff = now.minusSeconds(3600);
        if (bucket.size() >= MAX_TRACKED_IPS && !bucket.containsKey(key)) {
            bucket.entrySet().removeIf(entry -> {
                Deque<Instant> q = entry.getValue();
                synchronized (q) {
                    while (!q.isEmpty() && q.peekFirst().isBefore(cutoff)) {
                        q.pollFirst();
                    }
                    return q.isEmpty();
                }
            });
            if (bucket.size() >= MAX_TRACKED_IPS) {
                bucket.clear();
            }
        }
        Deque<Instant> q = bucket.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst().isBefore(cutoff)) {
                q.pollFirst();
            }
            if (q.size() >= maxPerHour) {
                return true;
            }
            q.addLast(now);
            return false;
        }
    }
}
