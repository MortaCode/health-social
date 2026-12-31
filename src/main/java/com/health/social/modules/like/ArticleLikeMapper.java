package com.health.social.modules.like;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface ArticleLikeMapper extends BaseMapper<ArticleLike> {

    /**
     * 批量 upsert 点赞关系（MySQL ON DUPLICATE KEY UPDATE）
     */
    int batchUpsert(@Param("list") List<ArticleLike> list);
}
