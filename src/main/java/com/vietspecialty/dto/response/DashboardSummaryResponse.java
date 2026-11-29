package com.vietspecialty.dto.response;

import java.math.BigDecimal;

public record DashboardSummaryResponse(
        BigDecimal totalRevenue,
        Long totalOrders,
        Long pendingOrders,
        Long shippingOrders,
        Long completedOrders,
        Long cancelledOrders,
        Long totalProducts,
        Long lowStockProducts,
        Double avgRating,
        /** Số đơn tính vào doanh thu (cùng điều kiện với totalRevenue, bảng chi tiết và biểu đồ). */
        Long revenueOrders,
        /** Doanh thu tạm giữ: đơn đã giao nhưng đang chờ duyệt hoàn tiền (chưa tính vào totalRevenue). */
        BigDecimal heldRevenue,
        Long heldOrders
) {}
