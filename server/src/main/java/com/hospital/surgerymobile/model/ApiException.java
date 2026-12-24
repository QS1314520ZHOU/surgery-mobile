package com.hospital.surgerymobile.model;

/** 带业务错误码的异常（如 403 无权确认、404 不存在、501 未配置）。 */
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
