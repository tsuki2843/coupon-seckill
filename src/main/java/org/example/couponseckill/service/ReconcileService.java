package org.example.couponseckill.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.couponseckill.common.Result;
import org.example.couponseckill.constant.MessageStatus;
import org.example.couponseckill.constant.RedisKey;
import org.example.couponseckill.entity.CouponBatch;
import org.example.couponseckill.entity.LocalMessage;
import org.example.couponseckill.entity.UserCoupon;
import org.example.couponseckill.mapper.CouponBatchMapper;
import org.example.couponseckill.mapper.LocalMessageMapper;
import org.example.couponseckill.mapper.UserCouponMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReconcileService {
    private final CouponBatchMapper batchMapper;
    private final UserCouponMapper userCouponMapper;
    private final LocalMessageMapper localMessageMapper;
    private final StringRedisTemplate redis;
    private final AlertService alertService;
    // 库存偏差阈值
    @Value("${coupon.reconcile.diff-threshold:5}")
    private long diffThreshold;

    @Value("${coupon.inflight-alert-minutes:5}")
    private int inflightAlertMinutes;
    // 逐批次算 expected，与 Redis 实际值比对
    public void reconcileAll() {
        List<CouponBatch> batches = batchMapper.selectList(null); // 个人项目全量扫；生产要分页
        int fixed = 0, alerted = 0;
        for (CouponBatch b : batches) {
            try {
                Result r = reconcileOne(b);
                if (r == Result.FIXED) fixed++;
                if (r == Result.ALERTED) alerted++;
            } catch (Exception e) {
                log.error("reconcile batch error, batchId={}", b.getId(), e);
            }
        }
        if (fixed > 0 || alerted > 0) {
            log.warn("reconcile done, fixed={}, alerted={}", fixed, alerted);
        }
    }

    private enum Result {
        OK,
        FIXED,
        ALERTED,
        SKIPPED
    }

    private Result reconcileOne(CouponBatch b) {
        String stockKey = RedisKey.stock(b.getId());
        String actualStr = redis.opsForValue().get(stockKey);
        // 未预热或已清理的批次跳过，不对账也不重建
        if (actualStr == null) {
            return Result.SKIPPED;
        }
        // 从 Redis 获取实际库存
        long dbIssued = count(userCouponMapper.selectCount(
                new LambdaQueryWrapper<UserCoupon>()
                        .eq(UserCoupon::getBatchId, b.getId())));
        // INIT(0) 和 SENT(1) 已预扣未落库
        long inflight = count(localMessageMapper.selectCount(
                new LambdaQueryWrapper<LocalMessage>()
                        .eq(LocalMessage::getBatchId, b.getId())
                        .in(LocalMessage::getStatus, MessageStatus.INIT, MessageStatus.SENT)));
        // 计算预期库存和偏差
        long expected = (long) b.getTotalStock() - dbIssued - inflight;
        long actual = Long.parseLong(actualStr);
        long diff = actual - expected;
        // 如果偏差为0，说明库存一致，无需修复
        if (diff == 0) {
            return Result.OK;
        }
        // 如果偏差超过阈值，报警
        if (Math.abs(diff) > diffThreshold) {
            alertService.warn("reconcile diff exceeds threshold",
                    String.format("batchId=%d, actual=%d, expected=%d, diff=%d, dbIssued=%d, inflight=%d, threshold=%d",
                            b.getId(), actual, expected, diff, dbIssued, inflight, diffThreshold));
            return Result.ALERTED;
        }

        redis.opsForValue().set(stockKey, String.valueOf(expected));
        log.warn("reconcile fixed, batchId={}, actual={} -> expected={}, diff={}, dbIssued={}, inflight={}",
                b.getId(), actual, expected, diff, dbIssued, inflight);
        return Result.FIXED;
    }
    // 超时警告：INIT/SENT 停留超过 N 分钟，对应对外 30 分钟承诺的内部预警线
    public void checkInflightTimeout() {
        LocalDateTime deadline = LocalDateTime.now().minusMinutes(inflightAlertMinutes);
        long count = count(localMessageMapper.selectCount(
                new LambdaQueryWrapper<LocalMessage>()
                        .in(LocalMessage::getStatus, MessageStatus.INIT, MessageStatus.SENT)
                        .lt(LocalMessage::getCreateTime, deadline)));
        if (count > 0) {
            alertService.warn("inflight timeout",
                    String.format("count=%d, olderThan=%dmin", count, inflightAlertMinutes));
        }
    }

    private long count(Long c) {
        return c == null ? 0L : c;
    }
}
