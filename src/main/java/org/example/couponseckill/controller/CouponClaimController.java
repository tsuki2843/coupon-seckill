package org.example.couponseckill.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.couponseckill.common.Result;
import org.example.couponseckill.dto.ClaimRequest;
import org.example.couponseckill.dto.ClaimResponse;
import org.example.couponseckill.service.CouponClaimService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/coupon")
@RequiredArgsConstructor
public class CouponClaimController {
    private final CouponClaimService claimService;

    @PostMapping("/claim")
    public Result<ClaimResponse> claim(@RequestHeader("X-User-Id") Long userId,
                                       @RequestBody @Valid ClaimRequest req) {
        return Result.success(claimService.claim(userId, req));
    }
}
