package org.example.couponseckill.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("coupon_template")
public class CouponTemplate {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String name;
    private String discountRule;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
