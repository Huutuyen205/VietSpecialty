package com.vietspecialty.exception;

import com.vietspecialty.service.WishlistService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.servlet.view.RedirectView;

@Slf4j
@Order(Ordered.LOWEST_PRECEDENCE)
@ControllerAdvice(annotations = Controller.class)
public class GlobalWebExceptionHandler {

    private final WishlistService wishlistService;

    public GlobalWebExceptionHandler() {
        this.wishlistService = null;
    }

    @Autowired
    public GlobalWebExceptionHandler(WishlistService wishlistService) {
        this.wishlistService = wishlistService;
    }

    /**
     * Lỗi nghiệp vụ: trả đúng mã HTTP của {@link ErrorCode} và đúng trang
     * (404 -> trang không tìm thấy, 403 -> trang không có quyền, 401 -> về trang đăng nhập, 4xx khác -> trang "yêu cầu không hợp lệ").
     */
    @ExceptionHandler(BusinessException.class)
    public ModelAndView handleBusinessException(BusinessException ex, HttpServletRequest request) {
        HttpStatus status = ex.getErrorCode().getHttpStatus();
        log.warn("Web business error [{}] {}: {}", request.getRequestURI(), status.value(), ex.getMessage());

        if (status == HttpStatus.UNAUTHORIZED) {
            return new ModelAndView(new RedirectView("/login", true));
        }
        String view = switch (status) {
            case NOT_FOUND -> "error/404";
            case FORBIDDEN -> "error/403";
            default -> status.is5xxServerError() ? "error/500" : "error/400";
        };
        ModelAndView mav = new ModelAndView(view);
        mav.setStatus(status);
        mav.addObject("errorCode", ex.getErrorCode().getCode());
        mav.addObject("errorMessage", ex.getMessage());
        mav.addObject("requestUri", request.getRequestURI());
        if (wishlistService != null) {
            wishlistService.applyModelAttributes(mav::addObject, request, null);
        }
        return mav;
    }

    @ExceptionHandler(AccessDeniedException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public String handleAccessDenied(AccessDeniedException ex, HttpServletRequest request, Model model) {
        log.warn("Web 403 Forbidden [{}]: {}", request.getRequestURI(), ex.getMessage());
        model.addAttribute("requestUri", request.getRequestURI());
        return "error/403";
    }

    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String handleNotFound(Exception ex, HttpServletRequest request, Model model) {
        log.debug("Web 404 Not Found: {}", request.getRequestURI());
        model.addAttribute("requestUri", request.getRequestURI());
        return "error/404";
    }

    /** Dữ liệu vượt ràng buộc CSDL mà form chưa chặn (số quá lớn, quá dài...): báo lỗi người dùng chứ không phải sự cố hệ thống. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public String handleDataIntegrity(DataIntegrityViolationException ex, HttpServletRequest request, Model model) {
        log.warn("Web data integrity violation [{}]: {}", request.getRequestURI(), ex.getMostSpecificCause().getMessage());
        model.addAttribute("errorMessage", "Dữ liệu bạn nhập vượt quá giới hạn cho phép hoặc không hợp lệ. Vui lòng kiểm tra lại và thử lại.");
        model.addAttribute("requestUri", request.getRequestURI());
        return "error/400";
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public String handleGeneralException(Exception ex, HttpServletRequest request, Model model) {
        log.error("Web 500 Internal Error on URI [{}]: ", request.getRequestURI(), ex);
        model.addAttribute("errorMessage", "Hệ thống gặp sự cố trong quá trình xử lý, vui lòng tải lại trang.");
        model.addAttribute("requestUri", request.getRequestURI());
        return "error/500";
    }
}
