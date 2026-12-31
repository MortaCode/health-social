package com.health.social;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 高并发健康社交平台 · 启动类
 *
 * <p>代码按「功能模块」组织，而非按技术分层：
 * <ul>
 *   <li>{@code common} / {@code config}：公共内核（Result / 异常 / 用户上下文 / Redis Key）与全局技术配置</li>
 *   <li>{@code infra.cache} / {@code infra.ratelimit}：与业务无关的技术基础设施（多级缓存 + 热点探测、令牌桶限流）</li>
 *   <li>{@code modules.article}：文章聚合根（发布门禁、详情、缓存预热），含热点探测与多级缓存接入</li>
 *   <li>{@code modules.like}：原子点赞与异步削峰（Lua + MQ 批量聚合落库 + 死信队列）</li>
 *   <li>{@code modules.feed}：推拉结合 Feed 流（Inbox 推模式 + 大 V 拉模式 + ZSet 时间分桶）与关注关系</li>
 *   <li>{@code modules.recommend}：推荐召回 / 排序 / 打散 / 曝光反馈</li>
 *   <li>{@code modules.compliance}：内容合规（机审、人审工单、阶梯处罚）</li>
 *   <li>{@code modules.comment}：评论与楼中楼</li>
 *   <li>{@code modules.donate}：公益打赏最终一致性（本地事务表 + T+1 对账）</li>
 *   <li>{@code modules.notification}：通知中心（事件 → MQ → 聚合 → 未读数）</li>
 *   <li>{@code modules.user}：用户档案读模型（跨模块共享）</li>
 *   <li>{@code modules.ops}：缓存 / 热点 / 点赞刷盘的运维接口</li>
 * </ul>
 *
 * <p>每个业务模块内部自带 Controller / Service / Mapper / Entity / 事件，
 * 跨模块只允许依赖对方的公开类与事件（Spring Event / MQ），不再有全局的
 * controller / service / mapper / entity 分层目录。
 *
 * <p>注意：本项目<b>没有</b>使用 Spring Cache 抽象（{@code @Cacheable}），
 * 而是直接操作 Caffeine + Redis 手写多级缓存 —— 因为需要"热点保活、单飞回源、
 * 跨节点失效广播"等行为，Spring Cache 的 CacheManager 抽象表达不了。
 * 所以这里不能加 {@code @EnableCaching}，否则会因缺少 CacheManager 而启动失败。
 */
@EnableAsync
@EnableScheduling
// Mapper 分散在各功能模块包内：按 @Mapper 注解扫描，避免把模块内的普通接口误注册成 Mapper
@MapperScan(basePackages = "com.health.social", annotationClass = Mapper.class)
@SpringBootApplication
public class HealthSocialApplication {

    public static void main(String[] args) {
        SpringApplication.run(HealthSocialApplication.class, args);
    }

    /** MyBatis-Plus 分页插件 */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
