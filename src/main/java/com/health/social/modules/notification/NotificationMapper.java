package com.health.social.modules.notification;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 通知 Mapper。
 */
@Mapper
public interface NotificationMapper extends BaseMapper<Notification> {

    /**
     * 按类型统计未读数（Redis 未读数缓存重建时使用）。
     *
     * @return 每行：{@code type}（通知类型）、{@code cnt}（未读条数）
     */
    @Select("SELECT `type` AS type, COUNT(*) AS cnt FROM t_notification "
            + "WHERE user_id = #{userId} AND read_status = 0 GROUP BY `type`")
    List<Map<String, Object>> countUnreadByType(@Param("userId") long userId);
}
