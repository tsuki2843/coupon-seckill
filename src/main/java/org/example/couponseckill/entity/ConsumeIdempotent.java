package org.example.couponseckill.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("consume_idempotent")
public class ConsumeIdempotent {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String requestId;
    private String consumerGroup;
    private LocalDateTime createTime;
}