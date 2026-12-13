package org.example.couponseckill.constant;

public enum ConsumeResult {
    CONSUMED,            // 落库成功
    ALREADY_CONSUMED,    // 幂等命中，已消费过，直接 ACK
    RETRY_SCHEDULED,     // 失败未超限，已设置 next_retry_time，ACK 交 Job 重投
    FAILED_ROLLED_BACK,  // 失败超限，已回补并置 FAILED，ACK
    NEED_RECONSUME       // 写重试记录也失败，不 ACK，让 MQ 重投兜底
}
