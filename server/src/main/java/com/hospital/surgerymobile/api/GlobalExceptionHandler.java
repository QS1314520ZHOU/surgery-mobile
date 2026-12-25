package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.security.LogSanitizer;
import com.hospital.surgerymobile.service.PatientExtrasService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;

import java.time.format.DateTimeParseException;

/**
 * 全局异常兜底：保证所有接口错误都返回统一信封 {@code {code,message,data}}，
 * 不再漏出 Spring 默认错误体（timestamp/status/error/path）或把内部异常
 * 细节回给前端。
 *
 * <p>错误码口径（与各 Controller 既有 catch 保持一致）：
 * <ul>
 *   <li>400 参数不合法（IllegalArgumentException、缺参、类型不匹配、JSON 不可读）</li>
 *   <li>401 未登录/登录失效/凭证错误（SecurityException）</li>
 *   <li>403 已登录但无权操作该资源（ApiException 403）</li>
 *   <li>404 资源不存在（ApiException/ShareAccessException 404）</li>
 *   <li>405/415 方法或媒体类型不支持；410 家属授权已撤销/过期</li>
 *   <li>501 平台/通道未配置；502 平台上游调用失败</li>
 *   <li>500 未预期异常：只回通用文案，堆栈记服务端日志</li>
 * </ul>
 *
 * <p>HTTP 状态：既有前端（web-patient/web-staff/小程序）以信封 {@code code}
 * 为准、业务错误走 HTTP 200 的 next 分支展示 message，故已知业务错误保持
 * HTTP 200 + 信封，避免前端未处理 error 分支时静默失败；未预期 500 与
 * 404/405/415（非业务路径）返回真实 HTTP 状态，保留弱网重试与监控语义。
 * 前端统一处理 error 分支后，可再把业务错误 HTTP 状态改为与 code 一致。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger LOG =
            LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 带业务错误码的异常：403/404/501/502 等，code 原样透传。 */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiResponse<Object>> handleApi(ApiException e) {
        return business(e.getCode(), e.getMessage());
    }

    /** 家属分享访问异常：404 不存在 / 410 已撤销或过期。 */
    @ExceptionHandler(PatientExtrasService.ShareAccessException.class)
    public ResponseEntity<ApiResponse<Object>> handleShare(
            PatientExtrasService.ShareAccessException e) {
        return business(e.getCode(), e.getMessage());
    }

    /** 未登录 / 登录失效 / 凭证错误。 */
    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<ApiResponse<Object>> handleSecurity(SecurityException e) {
        return business(401, e.getMessage());
    }

    /** 参数校验失败（含 NumberFormatException 等子类）。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Object>> handleIllegalArgument(
            IllegalArgumentException e) {
        return business(400, e.getMessage());
    }

    /** 日期参数格式错误（如 schedule?date=2026/01/01），不回英文解析细节。 */
    @ExceptionHandler(DateTimeParseException.class)
    public ResponseEntity<ApiResponse<Object>> handleDateParse(
            DateTimeParseException e) {
        return business(400, "日期格式不合法，须为 yyyy-MM-dd");
    }

    /** 缺少必填请求参数（如 operId）。 */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Object>> handleMissingParam(
            MissingServletRequestParameterException e) {
        return business(400, "缺少必填参数：" + e.getParameterName());
    }

    /** 参数类型不匹配（如 days=abc、since=abc、index=abc）。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Object>> handleTypeMismatch(
            MethodArgumentTypeMismatchException e) {
        return business(400, "参数 " + e.getName() + " 格式不合法");
    }

    /** 请求体不是合法 JSON / 字段类型不匹配，不回 Jackson 内部细节。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Object>> handleNotReadable(
            HttpMessageNotReadableException e) {
        return business(400, "请求体不是合法 JSON");
    }

    /** Bean Validation 校验失败（当前以服务层手工校验为主，保留兜底）。 */
    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public ResponseEntity<ApiResponse<Object>> handleBind(BindException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(f -> f.getField() + " " + f.getDefaultMessage())
                .orElse("参数校验失败");
        return business(400, message);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.error(405, "请求方法不支持"));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> handleMediaType(
            HttpMediaTypeNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiResponse.error(415, "Content-Type 不支持，须为 application/json"));
    }

    /** 路径不存在（需 spring.mvc.throw-exception-if-no-handler-found=true）。 */
    @ExceptionHandler(NoHandlerFoundException.class)
    public ResponseEntity<ApiResponse<Object>> handleNoHandler(
            NoHandlerFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.error(404, "接口不存在"));
    }

    /**
     * 未预期异常（含 IllegalStateException 等配置/内部错误）：
     * 回 500 通用文案，不泄露内部细节（如 Mongo 连接串、SQL、堆栈），
     * 服务端日志只记类名与脱敏消息（见下）。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> handleUnexpected(Exception e) {
        // 不打堆栈：异常消息可能带 Mongo 文档值（token/姓名）、连接串凭据或
        // 请求体片段（密码/身份证），堆栈头会原样进日志。只记类名+脱敏消息。
        LOG.error("未预期异常 {}: {}", e.getClass().getName(),
                LogSanitizer.sanitize(e.getMessage()));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error(500, "服务器内部错误，请稍后重试"));
    }

    /** 已知业务错误：HTTP 200 + 信封（前端契约，见类注释）。 */
    private ResponseEntity<ApiResponse<Object>> business(int code, String message) {
        int safeCode = code >= 400 && code <= 599 ? code : 500;
        // 上游 errmsg 等自由文本可能回显敏感参数，对外同样脱敏。
        String safeMessage = message == null || message.isBlank()
                ? "请求失败" : LogSanitizer.sanitize(message);
        return ResponseEntity.ok(ApiResponse.error(safeCode, safeMessage));
    }
}
