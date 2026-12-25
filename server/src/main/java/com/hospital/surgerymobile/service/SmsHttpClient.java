package com.hospital.surgerymobile.service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 短信平台 HTTP 抽象层：便于单测 mock，不真发短信。
 * 实现不得把含密钥/令牌的请求头、请求体（验证码/手机号）写进日志或异常。
 * 非 2xx 不抛异常，交 provider 解析平台错误码如实报错。
 */
public interface SmsHttpClient {

    Response execute(Request request);

    final class Request {
        private final String method;
        private final String url;
        private final Map<String, String> headers;
        private final String body;
        private final int timeoutSeconds;

        public Request(String method, String url, Map<String, String> headers,
                       String body, int timeoutSeconds) {
            this.method = method;
            this.url = url;
            this.headers = headers == null
                    ? new LinkedHashMap<>() : new LinkedHashMap<>(headers);
            this.body = body == null ? "" : body;
            this.timeoutSeconds = timeoutSeconds;
        }

        public String getMethod() { return method; }
        public String getUrl() { return url; }
        public Map<String, String> getHeaders() { return headers; }
        public String getBody() { return body; }
        public int getTimeoutSeconds() { return timeoutSeconds; }

        /** 脱敏 toString：URL 可能含参数、请求头含令牌、请求体含验证码，一律不回显。 */
        @Override
        public String toString() {
            return "SmsHttpRequest{method=" + method + ", url=***, headers=***, body=***}";
        }
    }

    final class Response {
        private final int statusCode;
        private final String body;

        public Response(int statusCode, String body) {
            this.statusCode = statusCode;
            this.body = body == null ? "" : body;
        }

        public int getStatusCode() { return statusCode; }
        public String getBody() { return body; }

        public boolean is2xx() {
            return statusCode >= 200 && statusCode < 300;
        }
    }

    /** 网络层异常：只带失败类别，不带 URL/请求头/请求体。 */
    class SmsHttpException extends RuntimeException {
        public SmsHttpException(String message) {
            super(message);
        }
    }
}
