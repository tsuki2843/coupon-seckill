package org.example.couponseckill.constant;

// 预扣结果枚举
public enum PreDeductResult {
    SUCCESS(1, "预扣成功"),
    SOLD_OUT(-1, "库存不足"),
    DUPLICATE(-2, "重复领取"),
    NOT_STARTED(-3, "活动未开始"),
    ENDED(-4, "活动已结束");

    private final int code;
    private final String msg;

    PreDeductResult(int code, String msg) {
        this.code = code;
        this.msg = msg;
    }

    public int getCode() { return code; }
    public String getMsg() { return msg; }

    // 根据code获取枚举(long->PreDeductResult)
    public static PreDeductResult fromCode(long code) {
        for (PreDeductResult r : values()) {
            if (r.code == code) return r;
        }
        throw new IllegalArgumentException("unknown pre-deduct code: " + code);
    }
}
