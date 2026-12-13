package org.example.couponseckill;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.example.couponseckill.constant.MessageStatus;
import org.example.couponseckill.constant.RedisKey;
import org.example.couponseckill.entity.LocalMessage;
import org.example.couponseckill.entity.UserCoupon;
import org.example.couponseckill.mapper.LocalMessageMapper;
import org.example.couponseckill.mapper.UserCouponMapper;
import org.example.couponseckill.service.CouponRedisService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;


@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EndToEndPressureTest {
    private static final Long BATCH_ID = 2001L;
    private static final Long TEMPLATE_ID = 1001L;
    private static final int STOCK = 100;
    private static final int CONCURRENCY = 200;
    private static final int TOTAL_REQUESTS = 1000;

    @LocalServerPort
    private int port;

    @Autowired
    private CouponRedisService redisService;
    @Autowired private LocalMessageMapper localMessageMapper;
    @Autowired private UserCouponMapper userCouponMapper;
    @Autowired private StringRedisTemplate redis;

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void endToEndPressure() throws Exception {
        resetEnv();
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENCY);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(TOTAL_REQUESTS);

        AtomicInteger success = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();
        AtomicInteger duplicate = new AtomicInteger();
        AtomicInteger error = new AtomicInteger();
        List<Long> latencies = Collections.synchronizedList(new ArrayList<>(TOTAL_REQUESTS));

        long wallStart = System.currentTimeMillis();

        for (int i = 0; i < TOTAL_REQUESTS; i++) {
            final long userId = 10000L + i;
            pool.submit(() -> {
                try {
                    start.await();
                    String body = "{\"templateId\":" + TEMPLATE_ID + ",\"batchId\":" + BATCH_ID + "}";
                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/coupon/claim"))
                            .timeout(Duration.ofSeconds(5))
                            .header("Content-Type", "application/json")
                            .header("X-User-Id", String.valueOf(userId))
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build();
                    long t0 = System.nanoTime();
                    HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                    latencies.add((System.nanoTime() - t0) / 1_000_000);

                    JsonNode node = json.readTree(resp.body());
                    int code = node.get("code").asInt();
                    switch (code) {
                        case 0     -> success.incrementAndGet();
                        case 4001  -> soldOut.incrementAndGet();
                        case 4002  -> duplicate.incrementAndGet();
                        default    -> { error.incrementAndGet(); System.err.println("unexpected: " + resp.body()); }
                    }
                } catch (Exception e) {
                    error.incrementAndGet();
                    e.printStackTrace();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(120, TimeUnit.SECONDS), "压测超时");
        pool.shutdown();
        long wallCost = System.currentTimeMillis() - wallStart;

        // 等消费完成：在途归零
        waitForConsume(60_000);

        int redisStock = redisService.getStock(BATCH_ID);
        long dbIssued = userCouponMapper.selectCount(
                new LambdaQueryWrapper<UserCoupon>().eq(UserCoupon::getBatchId, BATCH_ID));
        long inflight = localMessageMapper.selectCount(
                new LambdaQueryWrapper<LocalMessage>()
                        .eq(LocalMessage::getBatchId, BATCH_ID)
                        .in(LocalMessage::getStatus, MessageStatus.INIT, MessageStatus.SENT));

        Collections.sort(latencies);
        long p50 = latencies.get(latencies.size() / 2);
        long p95 = latencies.get((int) (latencies.size() * 0.95));
        long p99 = latencies.get((int) (latencies.size() * 0.99));
        double qps = TOTAL_REQUESTS * 1000.0 / wallCost;

        System.out.println("""
                ================ 压测报告 ================
                请求数: %d, 并发: %d, 耗时: %d ms, QPS: %.1f
                成功: %d, 库存不足: %d, 重复: %d, 错误: %d
                延迟 P50/P95/P99: %d / %d / %d ms
                最终 Redis 库存: %d
                DB 发券数: %d
                在途(INIT+SENT): %d
                三方对平: %d + %d + %d = %d (应等于 %d)
                ==========================================
                """.formatted(
                TOTAL_REQUESTS, CONCURRENCY, wallCost, qps,
                success.get(), soldOut.get(), duplicate.get(), error.get(),
                p50, p95, p99,
                redisStock, dbIssued, inflight,
                redisStock, dbIssued, inflight,
                redisStock + dbIssued + inflight, STOCK));

        // 核心断言
        assertEquals(STOCK, success.get(), "成功数必须等于库存");
        assertEquals(TOTAL_REQUESTS - STOCK, soldOut.get(), "其余必须库存不足");
        assertEquals(0, duplicate.get(), "不同用户不应重复");
        assertEquals(0, error.get(), "不应有系统错误");
        assertEquals(0, redisStock, "Redis 库存必须归零");
        assertEquals(STOCK, dbIssued, "DB 发券数必须等于库存");
        assertEquals(0, inflight, "消费完成后在途必须归零");
        assertEquals(STOCK, redisStock + dbIssued + inflight, "三方必须对平");
    }
    // 重置环境
    private void resetEnv() {
        redis.delete(RedisKey.userSet(BATCH_ID));
        redis.opsForValue().set(RedisKey.stock(BATCH_ID), String.valueOf(STOCK));
        redis.opsForValue().set(RedisKey.status(BATCH_ID), "1");
        localMessageMapper.delete(new LambdaQueryWrapper<LocalMessage>().eq(LocalMessage::getBatchId, BATCH_ID));
        userCouponMapper.delete(new LambdaQueryWrapper<UserCoupon>().eq(UserCoupon::getBatchId, BATCH_ID));
    }
    private void waitForConsume(long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Long pending = localMessageMapper.selectCount(
                    new LambdaQueryWrapper<LocalMessage>()
                            .eq(LocalMessage::getBatchId, BATCH_ID)
                            .in(LocalMessage::getStatus, MessageStatus.INIT, MessageStatus.SENT));
            if (pending != null && pending == 0) return;
            Thread.sleep(1000);
        }
        System.err.println("waitForConsume timeout");
    }

}
