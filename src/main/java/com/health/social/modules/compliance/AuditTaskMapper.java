package com.health.social.modules.compliance;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 审核工单 Mapper。
 *
 * <p>状态流转一律使用"条件更新"（{@code UPDATE ... WHERE id=? AND status='PENDING'}），
 * 以影响行数判断是否抢占成功 —— 两个审核员同时点通过/驳回时，只有一个能成功，
 * 避免同一工单被重复裁决（乐观状态机）。
 */
@Mapper
public interface AuditTaskMapper extends BaseMapper<AuditTask> {
}
