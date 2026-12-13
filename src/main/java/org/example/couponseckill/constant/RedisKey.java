package org.example.couponseckill.constant;

public final class RedisKey {
    private RedisKey() {
    }
    // HashTag 用 batchId，stock 与 user 同 slot
    public static String stock(Long batchId) { return "coupon:{" + batchId + "}:stock"; }
    public static String userSet(Long batchId) { return "coupon:{" + batchId + "}:user"; }
    public static String status(Long batchId) { return "coupon:{" + batchId + "}:status"; }
    // 记录缓存，防止重复记录；key 里带 userId，避免命中别人 requestId 时绕过归属校验
    public static String recordCache(Long userId, String requestId) {
        return "coupon:record:" + userId + ":" + requestId;
    }
    // 对轮询查询接口做单用户秒级限流，防止单个用户疯狂刷新、短时间发起大量请求打垮服务
    public static String pollLimit(Long userId, long windowSec) {
        return "coupon:poll:limit:" + userId + ":" + windowSec;
    }
}
