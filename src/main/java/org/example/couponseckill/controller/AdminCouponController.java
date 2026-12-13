package org.example.couponseckill.controller;

import lombok.RequiredArgsConstructor;
import org.example.couponseckill.common.Result;
import org.example.couponseckill.service.StockWarmUpService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/coupon")
@RequiredArgsConstructor
public class AdminCouponController {

    private final StockWarmUpService warmUpService;

    @PostMapping("/warmup/{batchId}")
    public Result<Void> warmUp(@PathVariable Long batchId) {
        warmUpService.warmUp(batchId);
        return Result.success(null);
    }
}
