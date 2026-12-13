package org.example.couponseckill.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.couponseckill.common.BizException;
import org.example.couponseckill.common.ErrorCode;
import org.example.couponseckill.constant.MessageStatus;
import org.example.couponseckill.constant.PreDeductResult;
import org.example.couponseckill.dto.ClaimRequest;
import org.example.couponseckill.dto.ClaimResponse;
import org.example.couponseckill.entity.CouponBatch;
import org.example.couponseckill.entity.LocalMessage;
import org.example.couponseckill.mapper.CouponBatchMapper;
import org.example.couponseckill.mapper.LocalMessageMapper;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class CouponClaimService {
    private final CouponBatchMapper batchMapper;
    private final LocalMessageMapper localMessageMapper;
    private final CouponRedisService couponRedisService;

    public ClaimResponse claim(Long userId, ClaimRequest req) {
        // 校验批次
        CouponBatch batch = batchMapper.selectById(req.getBatchId());
        if (batch == null || !batch.getTemplateId().equals(req.getTemplateId())) {
            throw new BizException(ErrorCode.BATCH_NOT_FOUND, "批次不存在");
        }
        // 生成请求 ID
        String requestId = IdWorker.getIdStr();
        // Lua原子预扣
        PreDeductResult r = couponRedisService.preDeduct(req.getBatchId(), userId, batch.getStartTime(), batch.getEndTime());

        if (r != PreDeductResult.SUCCESS){
            log.info("预扣失败，请求ID：{}，批次ID：{}，用户ID：{}，结果：{}", requestId, req.getBatchId(), userId, r);
            throw new BizException(mapCode(r),r.getMsg());
        }
        // 保存本地消息
        LocalMessage msg = new LocalMessage();
        msg.setId(IdWorker.getId());
        msg.setRequestId(requestId);
        msg.setUserId(userId);
        msg.setTemplateId(req.getTemplateId());
        msg.setBatchId(req.getBatchId());
        msg.setStatus(MessageStatus.INIT);
        msg.setRetryCount(0);

        try{
            localMessageMapper.insert(msg);
        }catch (Exception e){
            // 保存本地消息失败
            log.error("保存本地消息失败，请求ID：{}，批次ID：{}，用户ID：{}", requestId, batch.getId(), userId, e);
            safeRollback(batch.getId(), userId, requestId);
            throw new BizException(ErrorCode.SYSTEM_BUSY, "系统繁忙，请稍后再试");
        }
        log.info("保存本地消息成功，请求ID：{}，批次ID：{}，用户ID：{}", requestId, batch.getId(), userId);
        return new ClaimResponse(requestId, "PROCESSING");
    }
    private void safeRollback(Long batchId, Long userId, String requestId) {
        try {
            boolean rolled = couponRedisService.rollBack(batchId, userId);
            log.info("rollback done, requestId={}, rolledBack={}", requestId, rolled);
        } catch (Exception re) {
            // 回补本身失败：对账 Job 会以 DB 为准修复，这里只记录
            log.error("rollback redis failed, requestId={}, userId={}, batchId={}",
                    requestId, userId, batchId, re);
        }
    }
    private int mapCode(PreDeductResult r) {
        return switch (r) {
            case SOLD_OUT    -> ErrorCode.SOLD_OUT;
            case DUPLICATE   -> ErrorCode.DUPLICATE;
            case NOT_STARTED -> ErrorCode.NOT_STARTED;
            case ENDED       -> ErrorCode.ENDED;
            default          -> ErrorCode.SYSTEM_BUSY;
        };
    }
}
