package org.example.couponseckill.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class ClaimRequest {
    @NotNull(message = "templateId 不能为空")
    private Long templateId;

    @NotNull(message = "batchId 不能为空")
    private Long batchId;
}

