package com.hospital.surgerymobile.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.hospital.surgerymobile.model.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * 阿里云短信 Dysmsapi {@code SendSms}（2017-05-25，RPC 签名 HMAC-SHA1）。
 *
 * <p>不引阿里云 SDK：参数排序 + RFC3986 编码 + HMAC-SHA1 自行签名，
 * POST 表单发送（手机号/验证码不进 URL，避免网关日志留痕）。
 * 响应 {@code Code=OK} 为受理成功（BizId 对账）；其余 Code 如实 502，
 * 常见如 isv.BUSINESS_LIMIT_CONTROL（流控）、isv.SMS_SIGNATURE_ILLEGAL
 * （签名未审核）、isv.TEMPLATE_MISSING_PARAMETERS（模板变量对不上）。
 * AccessKey 建议用 RAM 子账号仅授权 dysms SendSms，密钥只走环境变量。</p>
 */
@Component
public class AliyunSmsProvider implements SmsProvider {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
                    .withZone(ZoneOffset.UTC);

    private final SmsProperties props;
    private final SmsHttpClient http;
    private final LongSupplier clock;

    @Autowired
    public AliyunSmsProvider(SmsProperties props, SmsHttpClient http) {
        this(props, http, System::currentTimeMillis);
    }

    AliyunSmsProvider(SmsProperties props, SmsHttpClient http, LongSupplier clock) {
        this.props = props;
        this.http = http;
        this.clock = clock;
    }

    @Override
    public String name() {
        return "aliyun";
    }

    @Override
    public String missingConfig() {
        return SmsProviderSupport.missing(
                "SMS_ALIYUN_ACCESS_KEY_ID", props.aliyunAccessKeyId,
                "SMS_ALIYUN_ACCESS_KEY_SECRET", props.aliyunAccessKeySecret,
                "SMS_ALIYUN_SIGN_NAME（或 SMS_SIGN_NAME）", props.aliyunSign(),
                "SMS_ALIYUN_TEMPLATE_CODE（或 SMS_TEMPLATE_CODE）", props.aliyunTemplate());
    }

    @Override
    public boolean configured() {
        return missingConfig().isEmpty();
    }

    @Override
    public SmsSendResult send(SmsMessage message) {
        SmsProviderSupport.requireConfigured("阿里云", missingConfig());
        SmsProviderSupport.requireHttpUrl(props.aliyunEndpoint, "阿里云");
        String codeParam = SmsProviderSupport.trimToEmpty(props.aliyunTemplateParamCode);
        String minutesParam = SmsProviderSupport.trimToEmpty(props.aliyunTemplateParamMinutes);
        if (!codeParam.matches("[A-Za-z0-9_]+")
                || (!minutesParam.isEmpty()
                        && !minutesParam.matches("[A-Za-z0-9_]+"))) {
            throw new ApiException(501,
                    "阿里云短信模板变量名配置不合法（SMS_ALIYUN_TEMPLATE_PARAM_*）");
        }
        Map<String, String> templateParam = new LinkedHashMap<>();
        templateParam.put(codeParam, message.getCode());
        if (!minutesParam.isEmpty()) {
            templateParam.put(minutesParam, String.valueOf(message.getTtlMinutes()));
        }
        String templateParamJson;
        try {
            templateParamJson = SmsProviderSupport.JSON
                    .writeValueAsString(templateParam);
        } catch (Exception e) {
            throw new ApiException(502, "阿里云短信请求组装失败");
        }

        Map<String, String> params = new TreeMap<>();
        params.put("AccessKeyId", props.aliyunAccessKeyId.trim());
        params.put("Action", "SendSms");
        params.put("Format", "JSON");
        params.put("PhoneNumbers", message.getPhone());
        params.put("RegionId", SmsProviderSupport.firstNonBlank(
                props.aliyunRegionId, "cn-hangzhou"));
        params.put("SignName", props.aliyunSign());
        params.put("SignatureMethod", "HMAC-SHA1");
        params.put("SignatureNonce", UUID.randomUUID().toString());
        params.put("SignatureVersion", "1.0");
        params.put("TemplateCode", props.aliyunTemplate());
        params.put("TemplateParam", templateParamJson);
        params.put("Timestamp", TIMESTAMP.format(
                Instant.ofEpochMilli(clock.getAsLong())));
        params.put("Version", "2017-05-25");
        params.put("Signature", sign(params, props.aliyunAccessKeySecret.trim()));

        StringBuilder body = new StringBuilder();
        params.forEach((k, v) -> {
            if (body.length() > 0) body.append('&');
            body.append(SmsProviderSupport.percentEncode(k)).append('=')
                    .append(SmsProviderSupport.percentEncode(v));
        });
        SmsHttpClient.Response resp;
        try {
            resp = http.execute(new SmsHttpClient.Request(
                    "POST", props.aliyunEndpoint.trim(),
                    Map.of("Content-Type",
                            "application/x-www-form-urlencoded; charset=utf-8"),
                    body.toString(), props.timeout()));
        } catch (SmsHttpClient.SmsHttpException e) {
            throw new ApiException(502, "阿里云" + e.getMessage());
        }
        JsonNode node = SmsProviderSupport.parseJson(resp.getBody(), "阿里云");
        String code = SmsProviderSupport.text(node, "Code");
        if ("OK".equals(code)) {
            return new SmsSendResult(name(),
                    SmsProviderSupport.text(node, "BizId"), code);
        }
        String detail = SmsProviderSupport.safeMessage(
                SmsProviderSupport.text(node, "Message"), message);
        throw new ApiException(502, "阿里云短信发送失败"
                + (code == null ? "（HTTP " + resp.getStatusCode() + "）"
                        : " " + code)
                + (detail == null ? "" : "：" + detail));
    }

    /** RPC 签名：POST&%2F&percentEncode(排序后 k=v& 串)，HMAC-SHA1(key=secret+&)。 */
    static String sign(Map<String, String> params, String accessKeySecret) {
        StringBuilder canonical = new StringBuilder();
        new TreeMap<>(params).forEach((k, v) -> {
            if (canonical.length() > 0) canonical.append('&');
            canonical.append(SmsProviderSupport.percentEncode(k)).append('=')
                    .append(SmsProviderSupport.percentEncode(v));
        });
        String stringToSign = "POST&%2F&"
                + SmsProviderSupport.percentEncode(canonical.toString());
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(
                    (accessKeySecret + "&").getBytes(StandardCharsets.UTF_8),
                    "HmacSHA1"));
            return Base64.getEncoder().encodeToString(
                    mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new ApiException(502, "阿里云短信签名失败");
        }
    }
}
