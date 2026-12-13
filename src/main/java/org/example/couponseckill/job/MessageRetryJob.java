package org.example.couponseckill.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import lombok.extern.slf4j.Slf4j;
import org.example.couponseckill.constant.MessageStatus;
import org.example.couponseckill.entity.LocalMessage;
import org.example.couponseckill.entity.UserCoupon;
import org.example.couponseckill.mapper.LocalMessageMapper;
import org.example.couponseckill.mapper.UserCouponMapper;
import org.example.couponseckill.mq.CouponClaimMessage;
import org.example.couponseckill.mq.CouponMessageProducer;
import org.example.couponseckill.service.CouponRedisService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;


@Slf4j
@Component
@RequiredArgsConstructor
public class MessageRetryJob {
    private static final int BATCH_LIMIT = 100;
    private static final int DISPATCH_PLACEHOLDER_SECONDS = 30;

    private final LocalMessageMapper localMessageMapper;
    private final UserCouponMapper userCouponMapper;
    private final CouponMessageProducer producer;
    private final CouponRedisService couponRedisService;
    // 最大重试次数
    @Value("${coupon.claim.max-retry:5}")
    private int maxRetry;
    // 退避基值，单位秒
    @Value("${coupon.claim.retry-backoff-seconds:5}")
    private int backoffBase;

    @Scheduled(fixedDelay = 5000)
    public void dispatch(){
        try {
            dispatchInit();
            dispatchRetry();
        } catch (Exception e){
            log.error("dispatch job error", e);
        }
    }
    // 首次递投，将状态从INIT->SENT
    private void dispatchInit(){
        // 批量查询状态为INIT的消息，最多BATCH_LIMIT条
        List<LocalMessage> list = localMessageMapper.selectList(
                new LambdaQueryWrapper<LocalMessage>()
                        .eq(LocalMessage::getStatus, MessageStatus.INIT)
                        .orderByAsc(LocalMessage::getId)
                        .last("limit " + BATCH_LIMIT));

        for (LocalMessage msg : list) {
            // 更新状态为SENT，防止多实例部署竞争
            int updated = localMessageMapper.update(null,
                    new LambdaUpdateWrapper<LocalMessage>()
                            .set(LocalMessage::getStatus, MessageStatus.SENT)
                            .eq(LocalMessage::getId, msg.getId())
                            .eq(LocalMessage::getStatus, MessageStatus.INIT));
            if (updated == 0) {
                continue;
            }
            doSend(msg, false);
        }
    }
    // 重试递投，将状态从SENT->SENT，并更新nextRetryTime
    private void dispatchRetry(){
        LocalDateTime now = LocalDateTime.now();
        // 批量查询状态为SENT且nextRetryTime小于当前时间的消息，最多BATCH_LIMIT条
        List<LocalMessage> list = localMessageMapper.selectList(
                new LambdaQueryWrapper<LocalMessage>()
                        .eq(LocalMessage::getStatus, MessageStatus.SENT)
                        .isNotNull(LocalMessage::getNextRetryTime)
                        .le(LocalMessage::getNextRetryTime, now)
                        .orderByAsc(LocalMessage::getNextRetryTime)
                        .last("limit " + BATCH_LIMIT));
        for (LocalMessage msg : list) {
            // 更新nextRetryTime为当前时间加DISPATCH_PLACEHOLDER_SECONDS
            int updated = localMessageMapper.update(null,
                    new LambdaUpdateWrapper<LocalMessage>()
                            .set(LocalMessage::getNextRetryTime,
                                    now.plusSeconds(DISPATCH_PLACEHOLDER_SECONDS))
                            .eq(LocalMessage::getId, msg.getId())
                            .eq(LocalMessage::getStatus, MessageStatus.SENT)
                            .eq(LocalMessage::getNextRetryTime, msg.getNextRetryTime()));
            // 如果更新失败，则跳过
            if (updated == 0) {
                continue;
            }
            // 重试发送消息
            doSend(msg, true);
        }
    }
    // 发送消息
    private void doSend(LocalMessage msg, boolean isRetry) {
        CouponClaimMessage payload = new CouponClaimMessage();
        payload.setRequestId(msg.getRequestId());
        payload.setUserId(msg.getUserId());
        payload.setTemplateId(msg.getTemplateId());
        payload.setBatchId(msg.getBatchId());
        payload.setSendTime(System.currentTimeMillis());

        try {
            producer.send(payload);
            // 投递成功：清空 next_retry_time，等待消费者回写 CONSUMED 或设置新的重试时
            localMessageMapper.update(null,
                    new LambdaUpdateWrapper<LocalMessage>()
                            .set(LocalMessage::getNextRetryTime, null)
                            .eq(LocalMessage::getId, msg.getId()));
            log.info("{} sent ok, requestId={}", isRetry ? "retry" : "init", msg.getRequestId());
        }catch (Exception e) {
            handleSendFailure(msg, e);
        }
    }
    // 处理发送失败
    private void handleSendFailure(LocalMessage msg, Exception e) {
        int nextRetryCount = msg.getRetryCount() + 1;
        log.error("mq send failed, requestId={}, retryCount={}",
                msg.getRequestId(), nextRetryCount, e);
        // 达到最大重试次数：检查用户是否已经领取
        if (nextRetryCount > maxRetry) {
            Long consumed = userCouponMapper.selectCount(
                    new LambdaQueryWrapper<UserCoupon>()
                            .eq(UserCoupon::getRequestId, msg.getRequestId()));
            // 如果用户未领取，则进行回滚
            if (consumed == 0) {
                try {
                    couponRedisService.rollBack(msg.getBatchId(), msg.getUserId());
                    log.info("rollback after send-retry exhausted, requestId={}", msg.getRequestId());
                } catch (Exception re) {
                    log.error("rollback failed, requestId={}", msg.getRequestId(), re);
                }
            }
            // 更新消息状态为 FAILED
            localMessageMapper.update(null,
                    new LambdaUpdateWrapper<LocalMessage>()
                            .set(LocalMessage::getStatus, MessageStatus.FAILED)
                            .set(LocalMessage::getErrorMsg, truncate(e.getMessage()))
                            .set(LocalMessage::getRetryCount, nextRetryCount)
                            .eq(LocalMessage::getId, msg.getId()));
        } else {
            // 更新重试次数和 next_retry_time
            long backoff = (long) backoffBase * nextRetryCount;
            // 更新 next_retry_time 为当前时间加退避时间
            localMessageMapper.update(null,
                    new LambdaUpdateWrapper<LocalMessage>()
                            .set(LocalMessage::getRetryCount, nextRetryCount)
                            .set(LocalMessage::getNextRetryTime, LocalDateTime.now().plusSeconds(backoff))
                            .set(LocalMessage::getErrorMsg, truncate(e.getMessage()))
                            .eq(LocalMessage::getId, msg.getId())
                            .eq(LocalMessage::getStatus, MessageStatus.SENT));
        }
    }
    // 截断字符串,防止过长
    private String truncate(String s) {
        if (s == null) return null;
        return s.length() > 500 ? s.substring(0, 500) : s;
    }

}
