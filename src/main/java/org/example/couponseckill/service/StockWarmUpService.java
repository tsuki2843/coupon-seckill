package org.example.couponseckill.service;

import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.couponseckill.constant.RedisKey;
import org.example.couponseckill.entity.CouponBatch;
import org.example.couponseckill.mapper.CouponBatchMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class StockWarmUpService {
    private final CouponBatchMapper batchMapper;
    private final StringRedisTemplate redis;

    // 热身库存
    public void warmUp(Long batchId) {
        CouponBatch batch = batchMapper.selectById(batchId);
        if(batch == null) {
            log.warn("warmUp 跳过, 批次不存在 {}", batchId);
            return;
        }
        // 库存：只有 key 不存在才初始化，避免应用重启覆盖已扣减库存
        Boolean created = redis.opsForValue()
                .setIfAbsent(RedisKey.stock(batchId), String.valueOf(batch.getTotalStock()));
        // 状态：计算实际状态
        int actualStatus = computeStatus(batch);
        redis.opsForValue().set(RedisKey.status(batchId), String.valueOf(actualStatus));

        log.info("warmUp 批次{}，初始化库存{}，实际状态{}", batchId, Boolean.TRUE.equals(created), String.valueOf(actualStatus));
    }
    // 预热未结束的批次
    public void warmUpAll() {
        LocalDateTime now = LocalDateTime.now();
        List<CouponBatch> list = new LambdaQueryChainWrapper<>(batchMapper)
                .gt(CouponBatch::getEndTime, now)
                .list();

        list.forEach(b->warmUp(b.getId()));
        log.info("warmUpAll 共初始化{}个批次", list.size());
    }
    //  根据时间派生状态：0未开始 1进行中 2已结束
    private int computeStatus(CouponBatch batch) {
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(batch.getStartTime())) return 0;
        if (now.isAfter(batch.getEndTime())) return 2;
        return 1;
    }
}
