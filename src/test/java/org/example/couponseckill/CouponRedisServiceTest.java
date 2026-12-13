package org.example.couponseckill;

import org.example.couponseckill.constant.PreDeductResult;
import org.example.couponseckill.constant.RedisKey;
import org.example.couponseckill.service.CouponRedisService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDateTime;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;


@SpringBootTest
class CouponRedisServiceTest {
    private static final Long BATCH_ID = 2001L;
    private static final int STOCK = 100;
    private static final int REQUEST_COUNT = 1000;

    @Autowired
    private CouponRedisService couponRedisService;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    public void setUp() {
        // 重置测试数据：库存 100，清空用户集合，状态进行中
        redis.delete(RedisKey.stock(BATCH_ID));
        redis.delete(RedisKey.userSet(BATCH_ID));
        redis.opsForValue().set(RedisKey.stock(BATCH_ID), String.valueOf(STOCK));
        redis.opsForValue().set(RedisKey.status(BATCH_ID), "1");
    }
    @Test
    void concurrentPreDeduct_shouldNotOversell() throws Exception {
        LocalDateTime start = LocalDateTime.now().minusHours(1);
        LocalDateTime end = LocalDateTime.now().plusHours(1);

        ExecutorService pool = Executors.newFixedThreadPool(REQUEST_COUNT);
        CountDownLatch ready = new CountDownLatch(REQUEST_COUNT);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(REQUEST_COUNT);

        AtomicInteger success = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();
        AtomicInteger duplicate = new AtomicInteger();

        for (int i = 0; i < REQUEST_COUNT; i++){
            final long useId = i;
            pool.submit(() -> {
                ready.countDown();
                try{
                    go.await();
                    PreDeductResult r = couponRedisService.preDeduct(BATCH_ID,useId,start,end);
                    switch (r){
                        case SUCCESS -> success.incrementAndGet();
                        case SOLD_OUT -> soldOut.incrementAndGet();
                        case DUPLICATE -> duplicate.incrementAndGet();
                        default -> fail("unexpected: " + r);
                    }
                }catch (Exception e){
                    fail(e);
                }finally {
                    done.countDown();
                }
            });
        }
        ready.await();
        go.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdown();

        System.out.printf("success=%d, soldOut=%d, duplicate=%d, remainStock=%d%n",
                success.get(), soldOut.get(), duplicate.get(),
                couponRedisService.getStock(BATCH_ID));

        assertEquals(STOCK, success.get(), "成功数必须等于库存");
        assertEquals(REQUEST_COUNT - STOCK, soldOut.get(), "其余全部库存不足");
        assertEquals(0, duplicate.get(), "不同用户不应触发重复");
        assertEquals(0, couponRedisService.getStock(BATCH_ID), "库存必须归零");
    }

    @Test
    void sameUserConcurrent_shouldOnlySucceedOnce() throws Exception {
        LocalDateTime start = LocalDateTime.now().minusHours(1);
        LocalDateTime end = LocalDateTime.now().plusHours(1);
        long userId = 999L;

        // 同上：线程数 = 任务数，避免 ready 闩锁永远等不到
        ExecutorService pool = Executors.newFixedThreadPool(50);
        CountDownLatch ready = new CountDownLatch(50);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(50);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger duplicate = new AtomicInteger();

        for (int i = 0; i < 50; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    PreDeductResult r = couponRedisService.preDeduct(BATCH_ID, userId, start, end);
                    if (r == PreDeductResult.SUCCESS) success.incrementAndGet();
                    if (r == PreDeductResult.DUPLICATE) duplicate.incrementAndGet();
                } catch (Exception e) {
                    fail(e);
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        go.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdown();

        assertEquals(1, success.get(), "同一用户只能成功一次");
        assertEquals(49, duplicate.get());
        assertEquals(STOCK - 1, couponRedisService.getStock(BATCH_ID));
    }

    @Test
    void rollback_shouldBeIdempotent() {
        LocalDateTime start = LocalDateTime.now().minusHours(1);
        LocalDateTime end = LocalDateTime.now().plusHours(1);
        long userId = 888L;

        // 预扣一次
        assertEquals(PreDeductResult.SUCCESS, couponRedisService.preDeduct(BATCH_ID, userId, start, end));
        assertEquals(STOCK - 1, couponRedisService.getStock(BATCH_ID));

        // 第一次回补：成功
        assertTrue(couponRedisService.rollBack(BATCH_ID, userId));
        assertEquals(STOCK, couponRedisService.getStock(BATCH_ID));

        // 第二次回补：幂等，不再加库存
        assertFalse(couponRedisService.rollBack(BATCH_ID, userId));
        assertEquals(STOCK, couponRedisService.getStock(BATCH_ID));
    }
}
