package org.example.couponseckill.mq;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.example.couponseckill.constant.ConsumeResult;
import org.example.couponseckill.service.CouponConsumeService;
import org.springframework.stereotype.Component;
import org.apache.rocketmq.spring.core.RocketMQListener;

@Slf4j
@Component
@RequiredArgsConstructor
@RocketMQMessageListener(
        topic = CouponMessageProducer.TOPIC,
        consumerGroup = CouponConsumeService.CONSUMER_GROUP
)
public class CouponClaimConsumer implements RocketMQListener<CouponClaimMessage> {
    private final CouponConsumeService consumeService;
    @Override
    public void onMessage(CouponClaimMessage msg) {
        ConsumeResult result = consumeService.consume(msg);
        // 如果需要重试，则抛出异常，由RocketMQ进行重试
        if (result == ConsumeResult.NEED_RECONSUME) {
            throw new RuntimeException("need reconsume, requestId=" + msg.getRequestId());
        }
    }

}
