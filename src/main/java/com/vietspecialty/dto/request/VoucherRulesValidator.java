package com.vietspecialty.dto.request;

import com.vietspecialty.domain.enums.DiscountType;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

public class VoucherRulesValidator implements ConstraintValidator<ValidVoucherRules, VoucherCreateRequest> {

    /** Cột DECIMAL(15,0) trong CSDL. */
    public static final BigDecimal MAX_MONEY = new BigDecimal("999999999999");
    public static final int MAX_COUNT = 1_000_000;

    public record Violation(String field, String message) {}

    /** Danh sách vi phạm theo từng ô nhập; dùng chung cho Bean Validation và service (phòng thủ cho API). */
    public static List<Violation> check(VoucherCreateRequest r) {
        List<Violation> v = new ArrayList<>();
        if (r == null) {
            return v;
        }
        BigDecimal value = r.discountValue();
        if (value != null) {
            if (value.stripTrailingZeros().scale() > 0) {
                v.add(new Violation("discountValue", "Giá trị giảm phải là số nguyên"));
            } else if (r.discountType() == DiscountType.PERCENT) {
                if (value.compareTo(BigDecimal.ONE) < 0 || value.compareTo(BigDecimal.valueOf(100)) > 0) {
                    v.add(new Violation("discountValue", "Phần trăm giảm phải từ 1 đến 100"));
                }
            } else if (value.compareTo(MAX_MONEY) > 0) {
                v.add(new Violation("discountValue", "Số tiền giảm tối đa 999.999.999.999₫"));
            }
        }
        if (r.maxDiscount() != null && (r.maxDiscount().signum() < 0 || r.maxDiscount().compareTo(MAX_MONEY) > 0)) {
            v.add(new Violation("maxDiscount", "Mức giảm tối đa phải từ 0 đến 999.999.999.999₫"));
        }
        if (r.minOrderValue() != null && r.minOrderValue().compareTo(MAX_MONEY) > 0) {
            v.add(new Violation("minOrderValue", "Giá trị đơn tối thiểu tối đa 999.999.999.999₫"));
        }
        if (r.usageLimit() != null && (r.usageLimit() < 1 || r.usageLimit() > MAX_COUNT)) {
            v.add(new Violation("usageLimit", "Số lượt dùng phải từ 1 đến 1.000.000"));
        }
        if (r.perUserLimit() != null && (r.perUserLimit() < 1 || r.perUserLimit() > MAX_COUNT)) {
            v.add(new Violation("perUserLimit", "Số lượt mỗi người phải từ 1 đến 1.000.000"));
        }
        if (r.startAt() != null && r.endAt() != null && !r.endAt().isAfter(r.startAt())) {
            v.add(new Violation("endAt", "Thời gian kết thúc phải sau thời gian bắt đầu"));
        }
        return v;
    }

    @Override
    public boolean isValid(VoucherCreateRequest request, ConstraintValidatorContext context) {
        List<Violation> violations = check(request);
        if (violations.isEmpty()) {
            return true;
        }
        context.disableDefaultConstraintViolation();
        for (Violation x : violations) {
            context.buildConstraintViolationWithTemplate(x.message()).addPropertyNode(x.field()).addConstraintViolation();
        }
        return false;
    }
}
