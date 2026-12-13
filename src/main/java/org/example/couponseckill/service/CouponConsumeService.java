package org.example.couponseckill.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.couponseckill.constant.ConsumeResult;
import org.example.couponseckill.constant.MessageStatus;
import org.example.couponseckill.entity.ConsumeIdempotent;
import org.example.couponseckill.entity.LocalMessage;
import org.example.couponseckill.entity.UserCoupon;
import org.example.couponseckill.mapper.ConsumeIdempotentMapper;
import org.example.couponseckill.mapper.LocalMessageMapper;
import org.example.couponseckill.mapper.UserCouponMapper;
import org.example.couponseckill.mq.CouponClaimMessage;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.beans.factory.annotation.Value;

import java.time.LocalDateTime;

@Slf4j
@Service
@RequiredArgsConstructor
public class CouponConsumeService {
    public static final String CONSUMER_GROUP = "coupon-consumer-group";

    private final LocalMessageMapper localMessageMapper;
    private final UserCouponMapper userCouponMapper;
    private final ConsumeIdempotentMapper idempotentMapper;
    private final CouponRedisService couponRedisService;
    private final TransactionTemplate transactionTemplate;
    // 重试次数
    @Value("${coupon.claim.max-retry:5}")
    private int maxRetry;
    // 重试间隔
    @Value("${coupon.claim.retry-backoff-seconds:5}")
    private int backoffBase;

    public ConsumeResult consume(CouponClaimMessage msg) {
        String requestId = msg.getRequestId();
        // 幂等表命中直接返回
        Long idemCount = idempotentMapper.selectCount(
                new LambdaQueryWrapper<ConsumeIdempotent>()
                        .eq(ConsumeIdempotent::getRequestId, requestId)
                        .eq(ConsumeIdempotent::getConsumerGroup, CONSUMER_GROUP));

        if (idemCount != null && idemCount > 0) {
            return ConsumeResult.ALREADY_CONSUMED;
        }
        // 查 local_message，判断是否已终结
        LocalMessage lm = localMessageMapper.selectOne(
                new LambdaQueryWrapper<LocalMessage>()
                        .eq(LocalMessage::getRequestId, requestId));
        if (lm == null) {
            log.error("local_message not found, requestId={}", requestId);
            return ConsumeResult.NEED_RECONSUME;
        }
        if (lm.getStatus() == MessageStatus.CONSUMED) {
            return ConsumeResult.ALREADY_CONSUMED;
        }
        if (lm.getStatus() == MessageStatus.FAILED || lm.getStatus() == MessageStatus.DEAD) {
            return ConsumeResult.ALREADY_CONSUMED;
        }
        // 事务落库：user_coupon + 幂等表 + 更新消息状态
        try {
            transactionTemplate.executeWithoutResult(status -> {
                UserCoupon uc = new UserCoupon();
                uc.setId(IdWorker.getId());
                uc.setUserId(msg.getUserId());
                uc.setTemplateId(msg.getTemplateId());
                uc.setBatchId(msg.getBatchId());
                uc.setRequestId(requestId);
                uc.setStatus(0);
                userCouponMapper.insert(uc);

                ConsumeIdempotent ci = new ConsumeIdempotent();
                ci.setId(IdWorker.getId());
                ci.setRequestId(requestId);
                ci.setConsumerGroup(CONSUMER_GROUP);
                idempotentMapper.insert(ci);

                localMessageMapper.update(null,
                        new LambdaUpdateWrapper<LocalMessage>()
                                .set(LocalMessage::getStatus, MessageStatus.CONSUMED)
                                .set(LocalMessage::getNextRetryTime, null)
                                .eq(LocalMessage::getId, lm.getId()));
            });
            log.info("consume success, requestId={}", requestId);
            return ConsumeResult.CONSUMED;
        } catch (DuplicateKeyException e) {
            return handleDuplicate(msg, lm, e);
        } catch (Exception e) {
            return handleFailure(msg, lm, e);
        }
    }
    // 唯一键冲突修复：之前已落库但幂等表没写或同 requestId 并发消费
    private ConsumeResult handleDuplicate(CouponClaimMessage msg, LocalMessage lm, DuplicateKeyException e) {
        String requestId = msg.getRequestId();
        // 查 user_coupon，判断是否已存在
        Long ucCount = userCouponMapper.selectCount(
                new LambdaQueryWrapper<UserCoupon>()
                        .eq(UserCoupon::getRequestId, requestId));
        // 如果 user_coupon 存在，说明是重复消费，返回 ALREADY_CONSUMED
        if (ucCount != null && ucCount > 0) {
            log.warn("duplicate consume, user_coupon already exists, requestId={}", requestId);
            try {
                // 补写幂等表 + 更新消息状态，保证后续重投快速命中幂等
                transactionTemplate.executeWithoutResult(status -> {
                    Long idem = idempotentMapper.selectCount(
                            new LambdaQueryWrapper<ConsumeIdempotent>()
                                    .eq(ConsumeIdempotent::getRequestId, requestId)
                                    .eq(ConsumeIdempotent::getConsumerGroup, CONSUMER_GROUP));
                    if (idem == null || idem == 0) {
                        ConsumeIdempotent ci = new ConsumeIdempotent();
                        ci.setId(IdWorker.getId());
                        ci.setRequestId(requestId);
                        ci.setConsumerGroup(CONSUMER_GROUP);
                        idempotentMapper.insert(ci);
                    }
                    localMessageMapper.update(null,
                            new LambdaUpdateWrapper<LocalMessage>()
                                    .set(LocalMessage::getStatus, MessageStatus.CONSUMED)
                                    .set(LocalMessage::getNextRetryTime, null)
                                    .eq(LocalMessage::getId, lm.getId()));
                });
            } catch (Exception ex) {
                log.error("repair after duplicate failed, requestId={}", requestId, ex);
                return ConsumeResult.NEED_RECONSUME;
            }
            return ConsumeResult.ALREADY_CONSUMED;
        }
        // 冲突但不是 user_coupon 造成的，记错误让 MQ 重投
        log.error("duplicate key but user_coupon missing, requestId={}", requestId, e);
        return ConsumeResult.NEED_RECONSUME;
    }
    // 普通失败：分级处理，写 DB 也失败则 NEED_RECONSUME
    private ConsumeResult handleFailure(CouponClaimMessage msg, LocalMessage lm, Exception e) {
        String requestId = msg.getRequestId();
        int nextRetryCount = lm.getRetryCount() + 1;
        log.error("consume failed, requestId={}, retryCount={}", requestId, nextRetryCount, e);

        try {
            if (nextRetryCount > maxRetry) {
                // 超限：先查 user_coupon，避免“已落库但事务报错”时误回补
                Long ucCount = userCouponMapper.selectCount(
                        new LambdaQueryWrapper<UserCoupon>()
                                .eq(UserCoupon::getRequestId, requestId));
                if (ucCount == null || ucCount == 0) {
                    try {
                        couponRedisService.rollBack(msg.getBatchId(), msg.getUserId());
                        log.info("rollback after consume-retry exhausted, requestId={}", requestId);
                    } catch (Exception re) {
                        log.error("rollback failed, requestId={}", requestId, re);
                    }
                }
                localMessageMapper.update(null,
                        new LambdaUpdateWrapper<LocalMessage>()
                                .set(LocalMessage::getStatus, MessageStatus.FAILED)
                                .set(LocalMessage::getRetryCount, nextRetryCount)
                                .set(LocalMessage::getNextRetryTime, null)
                                .set(LocalMessage::getErrorMsg, truncate(e.getMessage()))
                                .eq(LocalMessage::getId, lm.getId()));
                return ConsumeResult.FAILED_ROLLED_BACK;
            } else {
                long backoff = (long) backoffBase * nextRetryCount;
                localMessageMapper.update(null,
                        new LambdaUpdateWrapper<LocalMessage>()
                                .set(LocalMessage::getRetryCount, nextRetryCount)
                                .set(LocalMessage::getNextRetryTime, LocalDateTime.now().plusSeconds(backoff))
                                .set(LocalMessage::getErrorMsg, truncate(e.getMessage()))
                                .eq(LocalMessage::getId, lm.getId()));
                return ConsumeResult.RETRY_SCHEDULED;
            }
        } catch (Exception dbErr) {
            log.error("write retry record failed, requestId={}", requestId, dbErr);
            return ConsumeResult.NEED_RECONSUME;
        }
    }

    private String truncate(String s) {
        if (s == null) return null;
        return s.length() > 500 ? s.substring(0, 500) : s;
    }
}
