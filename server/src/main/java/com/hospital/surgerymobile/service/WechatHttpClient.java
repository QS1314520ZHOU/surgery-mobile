package com.hospital.surgerymobile.service;

/**
 * 微信开放接口 HTTP 抽象层：便于单测 mock，不连真实微信。
 * 实现不得把含 AppSecret/access_token 的 URL 写进日志或异常信息。
 */
public interface WechatHttpClient {

    /** GET 并返回响应体文本；网络层失败抛 WechatHttpException（不含完整 URL）。 */
    String get(String url);

    /** POST JSON 并返回响应体文本；网络层失败抛 WechatHttpException（不含完整 URL）。 */
    String postJson(String url, String jsonBody);

    /** 网络层异常：只带失败类别，不带含密钥的 URL。 */
    class WechatHttpException extends RuntimeException {
        public WechatHttpException(String message) {
            super(message);
        }
    }
}
