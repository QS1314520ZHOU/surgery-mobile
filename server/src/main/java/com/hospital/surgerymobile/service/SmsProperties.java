package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 短信配置（application.yml {@code sms.*}，全部参数走环境变量，密钥不入仓）。
 *
 * <p>{@code sms.provider=aliyun|tencent|hospital|none} 选择实现，默认 none；
 * 选了 provider 但缺必填参数时发送/校验如实报 501，不回退演示码、
 * 不伪造已发送。签名与模板：通用 {@code SMS_SIGN_NAME/SMS_TEMPLATE_CODE}
 * 作默认，各家 {@code SMS_<PROVIDER>_*} 可覆盖。</p>
 */
@Component
public class SmsProperties {

    @Value("${sms.provider:none}")
    String provider = "none";
    /** 绑定是否强制短信验证码（微信手机号已验证除外）；默认 false 保持身份证后四位口径。 */
    @Value("${sms.code-required:false}")
    boolean codeRequired;
    @Value("${sms.code-ttl-minutes:5}")
    int codeTtlMinutes = 5;
    @Value("${sms.resend-interval-seconds:60}")
    int resendIntervalSeconds = 60;
    @Value("${sms.max-verify-attempts:5}")
    int maxVerifyAttempts = 5;
    @Value("${sms.max-per-phone-per-hour:5}")
    int maxPerPhonePerHour = 5;
    @Value("${sms.max-per-phone-per-day:10}")
    int maxPerPhonePerDay = 10;
    @Value("${sms.max-per-visit-per-day:10}")
    int maxPerVisitPerDay = 10;
    @Value("${sms.max-per-client-per-hour:60}")
    int maxPerClientPerHour = 60;
    @Value("${sms.max-global-per-hour:1000}")
    int maxGlobalPerHour = 1000;
    @Value("${sms.timeout-seconds:10}")
    int timeoutSeconds = 10;
    /** 通用签名/模板（各家未单独配置时回退到此）。 */
    @Value("${sms.sign-name:}")
    String signName = "";
    @Value("${sms.template-code:}")
    String templateCode = "";

    // ---- 阿里云短信（Dysmsapi SendSms，RPC 签名 HMAC-SHA1） ----
    @Value("${sms.aliyun.access-key-id:}")
    String aliyunAccessKeyId = "";
    @Value("${sms.aliyun.access-key-secret:}")
    String aliyunAccessKeySecret = "";
    @Value("${sms.aliyun.sign-name:}")
    String aliyunSignName = "";
    @Value("${sms.aliyun.template-code:}")
    String aliyunTemplateCode = "";
    @Value("${sms.aliyun.endpoint:https://dysmsapi.aliyuncs.com/}")
    String aliyunEndpoint = "https://dysmsapi.aliyuncs.com/";
    @Value("${sms.aliyun.region-id:cn-hangzhou}")
    String aliyunRegionId = "cn-hangzhou";
    /** 模板中验证码变量名（模板 ${code} 时填 code）；有效期变量名可空。 */
    @Value("${sms.aliyun.template-param-code:code}")
    String aliyunTemplateParamCode = "code";
    @Value("${sms.aliyun.template-param-minutes:}")
    String aliyunTemplateParamMinutes = "";

    // ---- 腾讯云短信（SendSms 2021-01-11，TC3-HMAC-SHA256） ----
    @Value("${sms.tencent.secret-id:}")
    String tencentSecretId = "";
    @Value("${sms.tencent.secret-key:}")
    String tencentSecretKey = "";
    @Value("${sms.tencent.sdk-app-id:}")
    String tencentSdkAppId = "";
    @Value("${sms.tencent.sign-name:}")
    String tencentSignName = "";
    @Value("${sms.tencent.template-id:}")
    String tencentTemplateId = "";
    @Value("${sms.tencent.endpoint:https://sms.tencentcloudapi.com}")
    String tencentEndpoint = "https://sms.tencentcloudapi.com";
    @Value("${sms.tencent.region:ap-guangzhou}")
    String tencentRegion = "ap-guangzhou";
    /** 模板参数顺序，逗号分隔，取值 code/minutes，须与模板变量个数一致。 */
    @Value("${sms.tencent.template-params:code}")
    String tencentTemplateParams = "code";

    // ---- 院内短信平台（通用 HTTP POST 模板） ----
    @Value("${sms.hospital.url:}")
    String hospitalUrl = "";
    /** 请求头 JSON 对象，如 {"Authorization":"Bearer <院内令牌>"}；只走环境变量。 */
    @Value("${sms.hospital.headers-json:}")
    String hospitalHeadersJson = "";
    /**
     * 请求体模板，占位符 {{phone}} {{code}} {{signName}} {{templateCode}}
     * {{minutes}} {{purpose}}；为空用默认 JSON 体。
     */
    @Value("${sms.hospital.body-template:}")
    String hospitalBodyTemplate = "";
    @Value("${sms.hospital.content-type:application/json; charset=utf-8}")
    String hospitalContentType = "application/json; charset=utf-8";
    @Value("${sms.hospital.sign-name:}")
    String hospitalSignName = "";
    @Value("${sms.hospital.template-code:}")
    String hospitalTemplateCode = "";
    /** 成功判定：响应 JSON 路径（如 code / data.status / data[0].code）与期望值；路径为空只看 HTTP 2xx。 */
    @Value("${sms.hospital.success-json-path:}")
    String hospitalSuccessJsonPath = "";
    @Value("${sms.hospital.success-value:}")
    String hospitalSuccessValue = "";
    /** 失败原因/平台消息 ID 的响应 JSON 路径（可选，用于如实报错与对账）。 */
    @Value("${sms.hospital.message-json-path:}")
    String hospitalMessageJsonPath = "";
    @Value("${sms.hospital.message-id-json-path:}")
    String hospitalMessageIdJsonPath = "";

    String providerName() {
        return provider == null ? "none" : provider.trim().toLowerCase();
    }

    static String firstNonBlank(String preferred, String fallback) {
        if (preferred != null && !preferred.isBlank()) return preferred.trim();
        return fallback == null ? "" : fallback.trim();
    }

    String aliyunSign() { return firstNonBlank(aliyunSignName, signName); }
    String aliyunTemplate() { return firstNonBlank(aliyunTemplateCode, templateCode); }
    String tencentSign() { return firstNonBlank(tencentSignName, signName); }
    String tencentTemplate() { return firstNonBlank(tencentTemplateId, templateCode); }
    String hospitalSign() { return firstNonBlank(hospitalSignName, signName); }
    String hospitalTemplate() { return firstNonBlank(hospitalTemplateCode, templateCode); }

    int ttlMinutes() { return clamp(codeTtlMinutes, 1, 30); }
    int resendSeconds() { return clamp(resendIntervalSeconds, 0, 3600); }
    int maxAttempts() { return clamp(maxVerifyAttempts, 1, 10); }
    int timeout() { return clamp(timeoutSeconds, 1, 60); }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
