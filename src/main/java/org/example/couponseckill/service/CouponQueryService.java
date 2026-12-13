package org.example.couponseckill.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.couponseckill.common.BizException;
import org.example.couponseckill.common.ErrorCode;
import org.example.couponseckill.constant.MessageStatus;
import org.example.couponseckill.constant.RedisKey;
import org.example.couponseckill.dto.CouponRecordResponse;
import org.example.couponseckill.entity.LocalMessage;
import org.example.couponseckill.entity.UserCoupon;
import org.example.couponseckill.mapper.LocalMessageMapper;
import org.example.couponseckill.mapper.UserCouponMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class CouponQueryService {
    private static final int POLL_LIMIT_PER_SEC = 10;   // 每秒最多轮询 10 次
    private static final long PROCESSING_CACHE_SEC = 2;   // 处理中状态缓存 2 秒
    private static final long TERMINAL_CACHE_SEC = 60;   // 终端状态缓存 60 秒

    private final LocalMessageMapper localMessageMapper;
    private final UserCouponMapper userCouponMapper;
    private final StringRedisTemplate redis;

    public CouponRecordResponse query(Long userId, String requestId) {
        // 用户维度限流：固定窗口，1 秒最多 10 次
        if (!acquirePollPermit(userId)) {
            throw new BizException(ErrorCode.SYSTEM_BUSY, "请求过于频繁，请稍后重试");
        }
        // 缓存命中直接返回（key 带 userId，归属校验等价于已在 key 上完成）
        String cacheKey = RedisKey.recordCache(userId, requestId);
        String cached = redis.opsForValue().get(cacheKey);
        if (cached != null) {
            return fromCacheString(requestId, cached);
        }
        // 查询数据库local_message
        LocalMessage lm = localMessageMapper.selectOne(
                new LambdaQueryWrapper<LocalMessage>()
                        .eq(LocalMessage::getRequestId, requestId));
        CouponRecordResponse resp;
        // 处理 local_message 记录
        if (lm == null) {
            // 只对已受理请求返回 requestId，查不到说明参数错误或记录被清
            resp = build(requestId, "FAILED", null, "记录不存在或已过期");
            cache(userId, resp, TERMINAL_CACHE_SEC);
            return resp;
        }
        // 归属校验：防越权查别人的券
        if (!lm.getUserId().equals(userId)) {
            log.warn("query userId mismatch, requestId={}, owner={}, requester={}",
                    requestId, lm.getUserId(), userId);
            throw new BizException(ErrorCode.PARAM_ERROR, "无权查询该记录");
        }

        int st = lm.getStatus();
        if (st == MessageStatus.CONSUMED) {
            UserCoupon uc = userCouponMapper.selectOne(
                    new LambdaQueryWrapper<UserCoupon>()
                            .eq(UserCoupon::getRequestId, requestId));
            if (uc == null) {
                // 数据不一致：消息已消费但券没落库
                log.error("inconsistent: local_message CONSUMED but user_coupon missing, requestId={}", requestId);
                resp = build(requestId, "PROCESSING", null, "处理中");
                cache(userId, resp, PROCESSING_CACHE_SEC);
                return resp;
            }
            resp = build(requestId, "SUCCESS", uc.getId(), null);
            cache(userId, resp, TERMINAL_CACHE_SEC);
        } else if (st == MessageStatus.FAILED || st == MessageStatus.DEAD) {
            resp = build(requestId, "FAILED", null, lm.getErrorMsg() != null ? "领取失败，请重试" : "领取失败");
            cache(userId, resp, TERMINAL_CACHE_SEC);
        } else {
            // INIT(0) / SENT(1) 都算处理中
            resp = build(requestId, "PROCESSING", null, "处理中");
            cache(userId, resp, PROCESSING_CACHE_SEC);
        }
        return resp;
    }
    // 固定窗口限流：INCR + EXPIRE(可换滑动窗口)
    private boolean acquirePollPermit(Long userId) {
        long window = System.currentTimeMillis() / 1000;
        String key = RedisKey.pollLimit(userId, window);
        Long cnt = redis.opsForValue().increment(key);
        if (cnt != null && cnt == 1L) {
            redis.expire(key, 2, TimeUnit.SECONDS);
        }
        return cnt != null && cnt <= POLL_LIMIT_PER_SEC;
    }
    // 构建响应
    // build 方法里 set requestId
    private CouponRecordResponse build(String requestId, String status, Long couponId, String message) {
        CouponRecordResponse r = new CouponRecordResponse();
        r.setRequestId(requestId);
        r.setStatus(status);
        r.setCouponId(couponId);
        r.setMessage(message);
        return r;
    }
    // 缓存格式：status|couponId|message，避免引入 JSON 序列化依赖
    private void cache(Long userId, CouponRecordResponse r, long ttlSec) {
        String v = r.getStatus() + "|" + (r.getCouponId() == null ? "" : r.getCouponId())
                + "|" + (r.getMessage() == null ? "" : r.getMessage());
        redis.opsForValue().set(RedisKey.recordCache(userId, r.getRequestId()), v, ttlSec, TimeUnit.SECONDS);
    }
    // 从缓存字符串解析响应
    private CouponRecordResponse fromCacheString(String requestId, String v) {
        String[] parts = v.split("\\|", -1);
        CouponRecordResponse r = new CouponRecordResponse();
        r.setRequestId(requestId);
        r.setStatus(parts[0]);
        r.setCouponId(parts.length > 1 && !parts[1].isEmpty() ? Long.valueOf(parts[1]) : null);
        r.setMessage(parts.length > 2 && !parts[2].isEmpty() ? parts[2] : null);
        return r;
    }
}
