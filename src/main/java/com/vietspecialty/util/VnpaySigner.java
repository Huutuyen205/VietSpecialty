package com.vietspecialty.util;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Slf4j
public final class VnpaySigner {

    private VnpaySigner() {}

    /**
     * Tạo chuỗi băm HMAC-SHA512 chuẩn tài liệu kỹ thuật VNPay.
     */
    public static String hmacSHA512(final String key, final String data) {
        try {
            if (key == null || data == null) {
                throw new NullPointerException();
            }
            final Mac hmac512 = Mac.getInstance("HmacSHA512");
            byte[] hmacKeyBytes = key.getBytes(StandardCharsets.UTF_8);
            final SecretKeySpec secretKey = new SecretKeySpec(hmacKeyBytes, "HmacSHA512");
            hmac512.init(secretKey);
            byte[] dataBytes = data.getBytes(StandardCharsets.UTF_8);
            byte[] result = hmac512.doFinal(dataBytes);
            return HexFormat.of().formatHex(result);
        } catch (Exception ex) {
            log.error("Failed to generate HMAC-SHA512 signature for VNPay", ex);
            return "";
        }
    }

    /**
     * Thu thập các tham số query từ HttpServletRequest thành Map đơn trị cho VNPay.
     */
    public static Map<String, String> extractParams(HttpServletRequest request) {
        Map<String, String> params = new HashMap<>();
        request.getParameterMap().forEach((k, v) -> {
            if (v != null && v.length > 0) {
                params.put(k, v[0]);
            }
        });
        return params;
    }

    /**
     * Tạo chuỗi query string đã sắp xếp theo thứ tự alphabet của key và mã hóa URL.
     */
    public static String buildQueryString(Map<String, String> params) {
        return joinSortedParams(params, true);
    }

    /**
     * Tạo chuỗi hash data (nối các key=value bằng & trước khi ký HMAC).
     */
    public static String buildHashData(Map<String, String> params) {
        return joinSortedParams(params, false);
    }

    private static String joinSortedParams(Map<String, String> params, boolean encodeKey) {
        List<String> fieldNames = new ArrayList<>(params.keySet());
        Collections.sort(fieldNames);

        StringJoiner joiner = new StringJoiner("&");
        for (String fieldName : fieldNames) {
            String fieldValue = params.get(fieldName);
            if (fieldValue != null && !fieldValue.isBlank()) {
                String encodedKey = encodeKey
                        ? URLEncoder.encode(fieldName, StandardCharsets.US_ASCII)
                        : fieldName;
                joiner.add(encodedKey + "=" + URLEncoder.encode(fieldValue, StandardCharsets.US_ASCII));
            }
        }
        return joiner.toString();
    }
}

