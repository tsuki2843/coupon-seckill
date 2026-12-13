package org.example.couponseckill.job;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.couponseckill.service.ReconcileService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReconcileJob {
    private final ReconcileService reconcileService;
    // 每分钟执行一次
    @Scheduled(cron = "${coupon.reconcile.cron:0 */1 * * * ?}")
    public void reconcile() {
        try {
            reconcileService.reconcileAll();
        } catch (Exception e) {
            log.error("reconcile job error", e);
        }
    }

    @Scheduled(cron = "${coupon.reconcile.cron:0 */1 * * * ?}")
    public void checkInflight() {
        try {
            reconcileService.checkInflightTimeout();
        } catch (Exception e) {
            log.error("inflight check error", e);
        }
    }
}
