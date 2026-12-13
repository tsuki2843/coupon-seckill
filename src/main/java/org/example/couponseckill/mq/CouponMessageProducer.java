package org.example.couponseckill.mq;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class CouponMessageProducer {

    public static final String TOPIC = "coupon-claim-topic";

    private final RocketMQTemplate rocketMQTemplate;

    // 同步发送，失败抛异常由调用方处理；key 用 requestId 便于排查
    public void send(CouponClaimMessage msg) {
        Message<CouponClaimMessage> message = MessageBuilder.withPayload(msg)
                .setHeader(RocketMQHeaders.KEYS, msg.getRequestId())
                .build();
        rocketMQTemplate.syncSend(TOPIC, message, 3000);
        log.debug("mq sent, requestId={}", msg.getRequestId());
    }
}
