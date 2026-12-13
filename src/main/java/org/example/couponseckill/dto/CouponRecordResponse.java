package org.example.couponseckill.dto;

import lombok.Data;
@Data
public class CouponRecordResponse {
    private String requestId;
    private String status;    // PROCESSING / SUCCESS / FAILED
    private Long couponId;    // SUCCESS 时返回 user_coupon.id
    private String message;   // FAILED 时给用户看的原因
}
