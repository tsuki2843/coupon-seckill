package org.example.couponseckill.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class ClaimResponse {
    private String requestId;
    private String status;   // 固定 PROCESSING
}
