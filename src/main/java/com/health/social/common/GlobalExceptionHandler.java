package com.health.social.common;

import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理：把业务异常翻译成统一的 {@link Result} 结构。
 *
 * <p>增量改造前 {@code BizException}（限流 429、内容违规 4003、禁言 4030）会直接冒泡成 500，
 * 客户端拿不到可读的错误信息；这里统一收敛为 HTTP 200 + 业务码，
 * 与项目其他接口"永远返回 Result"的契约保持一致。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 业务异常：限流 429 / 内容拦截 4003 / 禁言 4030 / 参数错误 400 ... */
    @ExceptionHandler(BizException.class)
    public Result<Void> handleBiz(BizException e) {
        return Result.fail(e.getCode(), e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public Result<Void> handleIllegalArgument(IllegalArgumentException e) {
        return Result.fail(400, e.getMessage() == null ? "参数错误" : e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public Result<Void> handleException(Exception e) {
        log.error("[Global] 未处理异常", e);
        return Result.fail(500, "系统繁忙，请稍后重试");
    }
}
