package org.example.couponseckill.mq;

import lombok.Data;

import java.io.Serializable;

@Data
public class CouponClaimMessage implements Serializable {
    private static final long serialVersionUID = 1L;
    private String requestId;
    private Long userId;
    private Long templateId;
    private Long batchId;
    private Long sendTime;
}