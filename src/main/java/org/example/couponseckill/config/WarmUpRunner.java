package org.example.couponseckill.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.couponseckill.service.StockWarmUpService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class WarmUpRunner implements ApplicationRunner {
    private final StockWarmUpService WarmUpService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            WarmUpService.warmUpAll();
        }catch (Exception e) {
            log.error("WarmUp failed", e);
        }
    }

}
