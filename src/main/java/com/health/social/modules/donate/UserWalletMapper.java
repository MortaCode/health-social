package com.health.social.modules.donate;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;

@Mapper
public interface UserWalletMapper extends BaseMapper<UserWallet> {

    /**
     * 原子扣款：条件更新 + 乐观锁，返回影响行数（0 表示余额不足）
     */
    int deduct(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * 冲正退款
     */
    int refund(@Param("userId") Long userId, @Param("amount") BigDecimal amount);
}
