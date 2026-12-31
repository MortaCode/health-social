package com.health.social.modules.recommend;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 推荐反馈流水 Mapper（推荐模块）。
 */
@Mapper
public interface RecFeedbackMapper extends BaseMapper<RecFeedback> {

    /** 批量落库反馈流水 */
    int insertBatch(@Param("list") List<RecFeedback> list);
}
