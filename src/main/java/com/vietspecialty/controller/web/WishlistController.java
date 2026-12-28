package com.vietspecialty.controller.web;

import com.vietspecialty.dto.response.ProductCardResponse;
import com.vietspecialty.security.CurrentUser;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.WishlistService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Controller
@RequiredArgsConstructor
public class WishlistController {

    private final WishlistService wishlistService;

    @GetMapping({"/wishlist", "/account/wishlist"})
    public String wishlistPage(
            @CurrentUser CustomUserDetails userDetails,
            HttpServletRequest request,
            Model model
    ) {
        Set<Long> productIds = wishlistService.getRequestCachedWishlistIds(request, userDetails);
        List<ProductCardResponse> wishlistProducts = wishlistService.getWishlistProducts(productIds);
        model.addAttribute("wishlistProducts", wishlistProducts);
        model.addAttribute("wishlistIds", productIds);
        model.addAttribute("serverWishlistCount", productIds.size());
        model.addAttribute("serverWishlistIdsCsv",
                productIds.stream().map(String::valueOf).collect(Collectors.joining(",")));
        model.addAttribute("pageTitle", "Đặc sản yêu thích — VietSpecialty");
        return "web/wishlist";
    }

    @GetMapping("/api/wishlist/ids")
    @ResponseBody
    public Map<String, Object> getWishlistIdsApi(
            @CurrentUser CustomUserDetails userDetails,
            HttpServletRequest request
    ) {
        Set<Long> ids = wishlistService.getRequestCachedWishlistIds(request, userDetails);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("count", ids.size());
        res.put("ids", new ArrayList<>(ids));
        res.put("owner", userDetails != null ? userDetails.getUsername() : "guest");
        return res;
    }

    @PostMapping({"/wishlist/toggle", "/api/wishlist/toggle"})
    @ResponseBody
    public ResponseEntity<Map<String, Object>> toggleWishlistBody(
            @RequestParam(required = false) Long productId,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Wishlist-Owner", required = false) String expectedOwner,
            @CurrentUser CustomUserDetails userDetails,
            HttpServletRequest request
    ) {
        Long pid = productId;
        if (pid == null && body != null && body.get("productId") != null) {
            try {
                pid = Long.valueOf(body.get("productId").toString());
            } catch (NumberFormatException ignored) {
            }
        }
        if (pid == null) {
            return ResponseEntity.ok(Map.of("success", false, "message", "Thiếu productId"));
        }
        return toggleWishlist(pid, expectedOwner, userDetails, request);
    }

    @PostMapping({"/wishlist/toggle/{productId}", "/account/wishlist/toggle/{productId}", "/api/wishlist/toggle/{productId}"})
    @ResponseBody
    public ResponseEntity<Map<String, Object>> toggleWishlist(
            @PathVariable Long productId,
            @RequestHeader(value = "X-Wishlist-Owner", required = false) String expectedOwner,
            @CurrentUser CustomUserDetails userDetails,
            HttpServletRequest request
    ) {
        if (expectedOwner != null && !expectedOwner.isBlank()) {
            String actualOwner = userDetails != null ? userDetails.getUsername() : "guest";
            if (!expectedOwner.trim().equals(actualOwner)) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                        "success", false,
                        "message", "Phiên đăng nhập đã hết hạn hoặc thay đổi. Vui lòng tải lại trang."
                ));
            }
        }
        HttpSession session = request != null ? request.getSession(false) : null;
        return ResponseEntity.ok(wishlistService.toggleWishlist(productId, userDetails, session, request));
    }

    @PostMapping("/wishlist/clear")
    public String clearWishlist(
            @CurrentUser CustomUserDetails userDetails,
            HttpServletRequest request
    ) {
        HttpSession session = request != null ? request.getSession(false) : null;
        wishlistService.clearWishlist(userDetails, session, request);
        return "redirect:/wishlist";
    }
}
