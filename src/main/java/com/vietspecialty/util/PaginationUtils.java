package com.vietspecialty.util;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * Tiện ích chuẩn hóa phân trang, tránh page âm hoặc size quá lớn gây quá tải bộ nhớ/DB.
 */
public final class PaginationUtils {

    public static final int MAX_PAGE_SIZE = 100;

    private PaginationUtils() {}

    public static int safePage(int page) {
        return Math.max(0, page);
    }

    public static int safeSize(int size) {
        return Math.min(MAX_PAGE_SIZE, Math.max(1, size));
    }

    public static Pageable pageRequest(int page, int size) {
        return PageRequest.of(safePage(page), safeSize(size));
    }

    public static Pageable pageRequest(int page, int size, Sort sort) {
        return PageRequest.of(safePage(page), safeSize(size), sort);
    }
}
