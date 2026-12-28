package com.vietspecialty.controller.web;

import com.vietspecialty.security.CurrentUser;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.WishlistService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

@ControllerAdvice(annotations = Controller.class)
@RequiredArgsConstructor
public class WishlistModelAdvice {

    private final WishlistService wishlistService;

    @ModelAttribute
    public void populateServerWishlist(
            Model model,
            HttpServletRequest request,
            @CurrentUser CustomUserDetails userDetails
    ) {
        if (request != null) {
            Object handler = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
            if (handler instanceof HandlerMethod hm
                    && (hm.hasMethodAnnotation(ResponseBody.class)
                        || hm.getBeanType().isAnnotationPresent(RestController.class))) {
                return;
            }
        }
        wishlistService.applyModelAttributes(model::addAttribute, request, userDetails);
    }
}
