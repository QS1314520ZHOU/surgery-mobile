package com.hospital.surgerymobile.service;

import java.util.Map;

/**
 * 大模型 HTTP 抽象层：便于单测 mock，不连真实模型服务。
 * 实现不得把含 api-key 的请求头或完整 URL 写进日志/异常信息。
 */
public interface LlmHttpClient {

    /** POST JSON 并返回响应体文本；网络层失败抛 LlmHttpException（不含 URL/密钥）。 */
    String postJson(String url, String jsonBody, Map<String, String> headers,
                    int timeoutSeconds);

    class LlmHttpException extends RuntimeException {
        public LlmHttpException(String message) {
            super(message);
        }
    }
}
