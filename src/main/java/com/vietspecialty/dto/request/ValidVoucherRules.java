package com.vietspecialty.dto.request;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Quy tắc nghiệp vụ của voucher (phần trăm 1-100, giới hạn số, thời gian) kiểm tra ngay tại ô nhập tương ứng. */
@Documented
@Constraint(validatedBy = VoucherRulesValidator.class)
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface ValidVoucherRules {
    String message() default "Thông tin voucher không hợp lệ";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
