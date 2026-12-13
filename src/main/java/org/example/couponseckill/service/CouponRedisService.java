package org.example.couponseckill.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.couponseckill.constant.PreDeductResult;
import org.example.couponseckill.constant.RedisKey;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class CouponRedisService {
    private final StringRedisTemplate redis;

    @Qualifier("preDeductScript")
    private final DefaultRedisScript<Long> preDeductScript;

    @Qualifier("rollbackScript")
    private final DefaultRedisScript<Long> rollbackScript;

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    // 原子:预扣减优惠券
    public PreDeductResult preDeduct(Long batchId, Long userId, LocalDateTime startTime, LocalDateTime endTime) {
        long nowMs=System.currentTimeMillis();
        long startMs = startTime.atZone(ZONE).toInstant().toEpochMilli();
        long endMs = endTime.atZone(ZONE).toInstant().toEpochMilli();

        Long code = redis.execute(
                preDeductScript,
                List.of(RedisKey.stock(batchId),
                        RedisKey.userSet(batchId),
                        RedisKey.status(batchId)),
                userId.toString(),
                String.valueOf(nowMs),
                String.valueOf(startMs),
                String.valueOf(endMs)
        );
        if (code == null) {
            log.error("preDeduct script returned null, batchId={}, userId={}", batchId, userId);
            return PreDeductResult.SOLD_OUT;// 保守处理
        };
        return PreDeductResult.fromCode(code);
    }
    // 同步回补：幂等，已回补过或从未扣成功返回 false
    public boolean rollBack(Long batchId, Long userId) {
        Long r = redis.execute(
                rollbackScript,
                List.of(RedisKey.stock(batchId), RedisKey.userSet(batchId)),
                userId.toString()
        );
        return r != null && r == 1L;
    }
    public int getStock(Long batchId) {
        String v = redis.opsForValue().get(RedisKey.stock(batchId));
        return v == null ? -1 : Integer.parseInt(v);
    }
}
