package org.example.couponseckill.constant;

public class MessageStatus {
    private MessageStatus() {}
    public static final int INIT     = 0;  // 已插入，未投递
    public static final int SENT     = 1;  // 已投递，未消费成功
    public static final int CONSUMED = 2;  // 消费成功
    public static final int FAILED   = 3;  // 超限失败，已回补
    public static final int DEAD     = 4;  // 死信，待人工
}
