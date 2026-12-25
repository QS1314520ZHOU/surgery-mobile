package com.hospital.surgerymobile.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.hospital.surgerymobile.model.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * 腾讯云短信 {@code SendSms}（2021-01-11，TC3-HMAC-SHA256 签名）。
 *
 * <p>不引腾讯云 SDK：按云 API 3.0 规范自行组装 canonical request 签名。
 * 手机号 E.164（+86 前缀）；模板参数顺序由
 * {@code SMS_TENCENT_TEMPLATE_PARAMS} 配置（code/minutes 逗号分隔，
 * 个数须与审核模板变量一致）。响应 {@code SendStatusSet[0].Code=Ok}
 * 为受理成功（SerialNo 对账）；{@code Response.Error} 或非 Ok 如实 502。
 * SecretId/SecretKey 建议 CAM 子账号仅授权 sms:SendSms，密钥只走环境变量。</p>
 */
@Component
public class TencentSmsProvider implements SmsProvider {

    private static final String SERVICE = "sms";
    private static final String VERSION = "2021-01-11";
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private final SmsProperties props;
    private final SmsHttpClient http;
    private final LongSupplier clock;

    @Autowired
    public TencentSmsProvider(SmsProperties props, SmsHttpClient http) {
        this(props, http, System::currentTimeMillis);
    }

    TencentSmsProvider(SmsProperties props, SmsHttpClient http, LongSupplier clock) {
        this.props = props;
        this.http = http;
        this.clock = clock;
    }

    @Override
    public String name() {
        return "tencent";
    }

    @Override
    public String missingConfig() {
        return SmsProviderSupport.missing(
                "SMS_TENCENT_SECRET_ID", props.tencentSecretId,
                "SMS_TENCENT_SECRET_KEY", props.tencentSecretKey,
                "SMS_TENCENT_SDK_APP_ID", props.tencentSdkAppId,
                "SMS_TENCENT_SIGN_NAME（或 SMS_SIGN_NAME）", props.tencentSign(),
                "SMS_TENCENT_TEMPLATE_ID（或 SMS_TEMPLATE_CODE）", props.tencentTemplate());
    }

    @Override
    public boolean configured() {
        return missingConfig().isEmpty();
    }

    @Override
    public SmsSendResult send(SmsMessage message) {
        SmsProviderSupport.requireConfigured("腾讯云", missingConfig());
        URI endpoint = SmsProviderSupport.requireHttpUrl(
                props.tencentEndpoint, "腾讯云");
        if (endpoint.getPath() != null && !endpoint.getPath().isEmpty()
                && !"/".equals(endpoint.getPath())) {
            // TC3 canonical URI 固定为 /，endpoint 只填域名不带路径。
            throw new ApiException(501,
                    "腾讯云短信地址配置不合法（SMS_TENCENT_ENDPOINT 只填域名）");
        }
        List<String> templateParams = templateParams(message);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("PhoneNumberSet", List.of("+86" + message.getPhone()));
        payload.put("SmsSdkAppId", props.tencentSdkAppId.trim());
        payload.put("SignName", props.tencentSign());
        payload.put("TemplateId", props.tencentTemplate());
        payload.put("TemplateParamSet", templateParams);
        String body;
        try {
            body = SmsProviderSupport.JSON.writeValueAsString(payload);
        } catch (Exception e) {
            throw new ApiException(502, "腾讯云短信请求组装失败");
        }

        long timestamp = clock.getAsLong() / 1000L;
        String authorization = authorization(endpoint, body, timestamp);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", authorization);
        headers.put("Content-Type", "application/json; charset=utf-8");
        headers.put("Host", hostHeader(endpoint));
        headers.put("X-TC-Action", "SendSms");
        headers.put("X-TC-Version", VERSION);
        headers.put("X-TC-Timestamp", String.valueOf(timestamp));
        headers.put("X-TC-Region", SmsProviderSupport.firstNonBlank(
                props.tencentRegion, "ap-guangzhou"));
        SmsHttpClient.Response resp;
        try {
            resp = http.execute(new SmsHttpClient.Request(
                    "POST", props.tencentEndpoint.trim(), headers, body,
                    props.timeout()));
        } catch (SmsHttpClient.SmsHttpException e) {
            throw new ApiException(502, "腾讯云" + e.getMessage());
        }
        JsonNode root = SmsProviderSupport.parseJson(resp.getBody(), "腾讯云");
        JsonNode response = root.get("Response");
        if (response == null || !response.isObject()) {
            throw new ApiException(502, "腾讯云短信响应异常");
        }
        JsonNode error = response.get("Error");
        if (error != null && error.isObject()) {
            String code = SmsProviderSupport.text(error, "Code");
            String detail = SmsProviderSupport.safeMessage(
                    SmsProviderSupport.text(error, "Message"), message);
            throw new ApiException(502, "腾讯云短信发送失败"
                    + (code == null ? "" : " " + code)
                    + (detail == null ? "" : "：" + detail));
        }
        JsonNode statuses = response.get("SendStatusSet");
        if (statuses == null || !statuses.isArray() || statuses.isEmpty()) {
            throw new ApiException(502, "腾讯云短信响应缺少发送状态");
        }
        JsonNode first = statuses.get(0);
        String code = SmsProviderSupport.text(first, "Code");
        if ("Ok".equalsIgnoreCase(code == null ? "" : code)) {
            return new SmsSendResult(name(),
                    SmsProviderSupport.text(first, "SerialNo"), code);
        }
        String detail = SmsProviderSupport.safeMessage(
                SmsProviderSupport.text(first, "Message"), message);
        throw new ApiException(502, "腾讯云短信发送失败"
                + (code == null ? "（HTTP " + resp.getStatusCode() + "）"
                        : " " + code)
                + (detail == null ? "" : "：" + detail));
    }

    /** 模板参数按配置顺序填充：code=验证码、minutes=有效期分钟。 */
    private List<String> templateParams(SmsMessage message) {
        String spec = SmsProviderSupport.firstNonBlank(
                props.tencentTemplateParams, "code");
        List<String> out = new ArrayList<>();
        for (String token : spec.split(",")) {
            String t = token.trim().toLowerCase();
            if (t.isEmpty()) continue;
            if ("code".equals(t)) {
                out.add(message.getCode());
            } else if ("minutes".equals(t)) {
                out.add(String.valueOf(message.getTtlMinutes()));
            } else {
                throw new ApiException(501,
                        "腾讯云短信模板参数配置不合法（SMS_TENCENT_TEMPLATE_PARAMS 仅支持 code/minutes）");
            }
        }
        if (out.isEmpty()) {
            throw new ApiException(501,
                    "腾讯云短信模板参数配置不合法（SMS_TENCENT_TEMPLATE_PARAMS 不能为空）");
        }
        return out;
    }

    /** TC3-HMAC-SHA256 Authorization 头（签名材料不进日志）。 */
    private String authorization(URI endpoint, String body, long timestamp) {
        String date = DATE.format(Instant.ofEpochSecond(timestamp));
        String canonicalRequest = "POST\n/\n\n"
                + "content-type:application/json; charset=utf-8\n"
                + "host:" + hostHeader(endpoint) + "\n\n"
                + "content-type;host\n"
                + sha256Hex(body);
        String credentialScope = date + "/" + SERVICE + "/tc3_request";
        String stringToSign = "TC3-HMAC-SHA256\n" + timestamp + "\n"
                + credentialScope + "\n" + sha256Hex(canonicalRequest);
        byte[] secretDate = hmac(("TC3" + props.tencentSecretKey.trim())
                .getBytes(StandardCharsets.UTF_8), date);
        byte[] secretService = hmac(secretDate, SERVICE);
        byte[] secretSigning = hmac(secretService, "tc3_request");
        String signature = hex(hmac(secretSigning, stringToSign));
        return "TC3-HMAC-SHA256 Credential=" + props.tencentSecretId.trim()
                + "/" + credentialScope
                + ", SignedHeaders=content-type;host, Signature=" + signature;
    }

    private static String hostHeader(URI endpoint) {
        String host = endpoint.getHost();
        int port = endpoint.getPort();
        boolean defaultPort = port < 0
                || ("https".equalsIgnoreCase(endpoint.getScheme()) && port == 443)
                || ("http".equalsIgnoreCase(endpoint.getScheme()) && port == 80);
        return defaultPort ? host : host + ":" + port;
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new ApiException(502, "腾讯云短信签名失败");
        }
    }

    private static String sha256Hex(String data) {
        try {
            return hex(MessageDigest.getInstance("SHA-256")
                    .digest(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new ApiException(502, "腾讯云短信签名失败");
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
