package com.vietspecialty.domain.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Loại sự kiện đặc biệt trong hành trình đơn (khi không đổi trạng thái đơn nhưng cần nhãn riêng). */
@Getter
@RequiredArgsConstructor
public enum OrderEventType {
    REFUND_REQUESTED("Yêu cầu hoàn tiền"),
    REFUND_CONFIRMED("Đã hoàn tiền");

    private final String label;
}
