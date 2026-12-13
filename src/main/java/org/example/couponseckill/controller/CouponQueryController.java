package org.example.couponseckill.controller;

import lombok.RequiredArgsConstructor;
import org.example.couponseckill.common.Result;
import org.example.couponseckill.dto.CouponRecordResponse;
import org.example.couponseckill.service.CouponQueryService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/coupon")
@RequiredArgsConstructor
public class CouponQueryController {

    private final CouponQueryService queryService;

    @GetMapping("/record")
    public Result<CouponRecordResponse> record(@RequestHeader("X-User-Id") Long userId,
                                               @RequestParam String requestId) {
        return Result.success(queryService.query(userId, requestId));
    }
}
