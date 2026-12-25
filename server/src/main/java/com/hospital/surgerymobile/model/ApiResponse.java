package com.hospital.surgerymobile.model;

/** 统一 API 响应。 */
public class ApiResponse<T> {
    private int code;
    private String message;
    private T data;

    public ApiResponse() {}

    public ApiResponse(int code, String message, T data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "ok", data);
    }

    public static <T> ApiResponse<T> error(int code, String message) {
        // 异常 message 可能为 null（如 NPE）：信封 message 永不为 null/空，
        // 前端可直接展示，不出现 "null" 字面量。
        String safe = message == null || message.isBlank() ? "请求失败" : message;
        return new ApiResponse<>(code, safe, null);
    }

    public int getCode() { return code; }
    public void setCode(int code) { this.code = code; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public T getData() { return data; }
    public void setData(T data) { this.data = data; }
}
