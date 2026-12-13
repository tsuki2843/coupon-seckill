package org.example.couponseckill.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("local_message")
public class LocalMessage {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String requestId;
    private Long userId;
    private Long templateId;
    private Long batchId;
    private Integer status;
    private Integer retryCount;
    private LocalDateTime nextRetryTime;
    private String errorMsg;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}