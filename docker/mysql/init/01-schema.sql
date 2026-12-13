CREATE DATABASE IF NOT EXISTS coupon DEFAULT CHARSET utf8mb4;
USE coupon;

DROP TABLE IF EXISTS coupon_template;
CREATE TABLE coupon_template (
                                 id BIGINT PRIMARY KEY COMMENT '模板ID',
                                 name VARCHAR(128) NOT NULL COMMENT '模板名称',
                                 discount_rule VARCHAR(512) COMMENT '优惠规则描述',
                                 create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                                 update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='优惠券模板';

DROP TABLE IF EXISTS coupon_batch;
CREATE TABLE coupon_batch (
                              id BIGINT PRIMARY KEY COMMENT '批次ID',
                              template_id BIGINT NOT NULL COMMENT '模板ID',
                              total_stock INT NOT NULL COMMENT '总库存',
                              start_time DATETIME NOT NULL COMMENT '开始时间',
                              end_time DATETIME NOT NULL COMMENT '结束时间',
                              status TINYINT NOT NULL DEFAULT 0 COMMENT '0未开始 1进行中 2已结束',
                              version INT NOT NULL DEFAULT 0 COMMENT '乐观锁版本，预留',
                              create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                              update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                              KEY idx_template (template_id),
                              KEY idx_status_time (status, start_time, end_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='优惠券批次';

DROP TABLE IF EXISTS user_coupon;
CREATE TABLE user_coupon (
                             id BIGINT PRIMARY KEY COMMENT '主键',
                             user_id BIGINT NOT NULL,
                             template_id BIGINT NOT NULL,
                             batch_id BIGINT NOT NULL,
                             request_id VARCHAR(64) NOT NULL,
                             status TINYINT NOT NULL DEFAULT 0 COMMENT '0未使用 1锁定 2已核销 3已过期',
                             create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                             update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                             UNIQUE KEY uk_user_batch (user_id, template_id, batch_id),
                             UNIQUE KEY uk_request (request_id),
                             KEY idx_user (user_id),
                             KEY idx_batch_status (batch_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户优惠券';

DROP TABLE IF EXISTS local_message;
CREATE TABLE local_message (
                               id BIGINT PRIMARY KEY,
                               request_id VARCHAR(64) NOT NULL,
                               user_id BIGINT NOT NULL,
                               template_id BIGINT NOT NULL,
                               batch_id BIGINT NOT NULL,
                               status TINYINT NOT NULL DEFAULT 0 COMMENT '0INIT 1SENT 2CONSUMED 3FAILED 4DEAD',
                               retry_count INT NOT NULL DEFAULT 0,
                               next_retry_time DATETIME DEFAULT NULL,
                               error_msg VARCHAR(512) DEFAULT NULL,
                               create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                               update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                               UNIQUE KEY uk_request (request_id),
                               KEY idx_status_retry (status, next_retry_time),
                               KEY idx_batch_status (batch_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='本地消息表';

DROP TABLE IF EXISTS consume_idempotent;
CREATE TABLE consume_idempotent (
                                    id BIGINT PRIMARY KEY,
                                    request_id VARCHAR(64) NOT NULL,
                                    consumer_group VARCHAR(64) NOT NULL,
                                    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                                    UNIQUE KEY uk_request_group (request_id, consumer_group)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消费幂等表';

-- 初始化数据：一个模板 + 一个进行中的批次，方便本地测试
INSERT INTO coupon_template (id, name, discount_rule) VALUES (1001, '新人满减券', '满100减20');

INSERT INTO coupon_batch (id, template_id, total_stock, start_time, end_time, status)
VALUES (2001, 1001, 100, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 1 DAY), 1);