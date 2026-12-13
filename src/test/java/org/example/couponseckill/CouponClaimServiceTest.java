package org.example.couponseckill;

import org.example.couponseckill.common.BizException;
import org.example.couponseckill.constant.RedisKey;
import org.example.couponseckill.dto.ClaimRequest;
import org.example.couponseckill.entity.CouponBatch;
import org.example.couponseckill.entity.LocalMessage;
import org.example.couponseckill.mapper.CouponBatchMapper;
import org.example.couponseckill.mapper.LocalMessageMapper;
import org.example.couponseckill.service.CouponClaimService;
import org.example.couponseckill.service.CouponRedisService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

@SpringBootTest
class CouponClaimServiceTest {

    private static final Long BATCH_ID = 2001L;
    private static final Long TEMPLATE_ID = 1001L;

    @Autowired
    private CouponClaimService claimService;
    @Autowired
    private CouponRedisService redisService;
    @Autowired
    private StringRedisTemplate redis;
    @MockitoBean
    private LocalMessageMapper localMessageMapper;
    // 批次查询也要 mock：否则会读真实库里的 2001 行，
    // 它的 end_time 早就过期，preDeduct 会先在 Lua 时间校验里返回 -4(ENDED)，压根走不到 insert
    @MockitoBean
    private CouponBatchMapper batchMapper;

    @BeforeEach
    void setUp() {
        redis.delete(RedisKey.userSet(BATCH_ID));
        redis.opsForValue().set(RedisKey.stock(BATCH_ID), "100");
        redis.opsForValue().set(RedisKey.status(BATCH_ID), "1");

        LocalDateTime now = LocalDateTime.now();
        CouponBatch batch = new CouponBatch();
        batch.setId(BATCH_ID);
        batch.setTemplateId(TEMPLATE_ID);
        batch.setTotalStock(100);
        batch.setStartTime(now.minusHours(1));
        batch.setEndTime(now.plusHours(1));
        batch.setStatus(1);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch);
    }

    @Test
    void insertMessageFail_shouldRollbackRedis() {
        long userId = 20001L;
        int before = redisService.getStock(BATCH_ID);

        // 让 insert 抛异常，触发同步回补
        doThrow(new RuntimeException("db down")).when(localMessageMapper).insert(any(LocalMessage.class));

        ClaimRequest req = new ClaimRequest();
        req.setTemplateId(TEMPLATE_ID);
        req.setBatchId(BATCH_ID);

        BizException ex = assertThrows(BizException.class, () -> claimService.claim(userId, req));
        assertEquals(4005, ex.getCode(), "应返回系统繁忙");

        // 库存已回补，user 标记已清除
        assertEquals(before, redisService.getStock(BATCH_ID), "库存必须回补");
        assertEquals(0L, redis.opsForSet().size(RedisKey.userSet(BATCH_ID)), "用户标记必须清除");
    }
}
