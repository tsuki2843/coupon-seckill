package org.example.couponseckill.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class AlertService {

    // error日志打印
    public void warn(String title, String detail) {
        log.error("[ALERT] {} | {}", title, detail);
    }
}
