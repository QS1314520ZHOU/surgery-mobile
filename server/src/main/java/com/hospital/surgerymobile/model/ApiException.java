package com.hospital.surgerymobile.model;

/** 带业务错误码的异常。错误码口径见 api.GlobalExceptionHandler 类注释：
 * 400 参数不合法（IllegalArgumentException）/ 401 未登录或凭证错误
 * （SecurityException）/ 403 无权操作 / 404 不存在 / 410 已撤销过期 /
 * 501 未配置 / 502 上游失败 / 500 未预期异常。 */
public class ApiException extends RuntimeException {
    private final int code;

    public ApiException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
