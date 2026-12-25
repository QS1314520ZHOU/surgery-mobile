package com.hospital.surgerymobile.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.hospital.surgerymobile.model.ApiException;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 院内短信平台通用适配：不同医院的短信网关接口各异，
 * 用可配置 URL / 请求头 / 请求体模板 / 成功判定对接，不改代码。
 *
 * <ul>
 *   <li>URL：{@code SMS_HOSPITAL_URL}（内网 http 或 https；令牌不拼 URL，
 *       放请求头，避免网关日志留痕）。</li>
 *   <li>请求头：{@code SMS_HOSPITAL_HEADERS_JSON} JSON 对象
 *       （如 Authorization 令牌，只走环境变量）。</li>
 *   <li>请求体模板：{@code SMS_HOSPITAL_BODY_TEMPLATE}，占位符
 *       {@code {{phone}} {{code}} {{signName}} {{templateCode}}
 *       {{minutes}} {{purpose}}}；为空用默认 JSON 体。JSON 体自动转义
 *       填充值，表单体自动 URL 编码。未知占位符报 501 不发送，
 *       避免把模板原文当短信发出去。</li>
 *   <li>成功判定：HTTP 2xx 且（配置了
 *       {@code SMS_HOSPITAL_SUCCESS_JSON_PATH} 时）该 JSON 路径值等于
 *       {@code SMS_HOSPITAL_SUCCESS_VALUE}；路径支持 {@code data.status}、
 *       {@code data[0].code}。失败原因/平台消息 ID 路径可选配置。</li>
 * </ul>
 *
 * <p>若院内平台要求签名算法（HMAC/国密等）或非 JSON 响应，
 * 本通用适配覆盖不了，需按院方接口文档再加专用 provider。</p>
 */
@Component
public class HospitalSmsProvider implements SmsProvider {

    private static final Pattern PLACEHOLDER =
            Pattern.compile("\\{\\{\\s*([A-Za-z]+)\\s*}}");
    private static final Pattern HEADER_NAME =
            Pattern.compile("[!#$%&'*+\\-.^_`|~0-9A-Za-z]+");
    private static final String DEFAULT_BODY =
            "{\"phone\":\"{{phone}}\",\"code\":\"{{code}}\","
                    + "\"signName\":\"{{signName}}\","
                    + "\"templateCode\":\"{{templateCode}}\","
                    + "\"expireMinutes\":{{minutes}},\"purpose\":\"{{purpose}}\"}";

    private final SmsProperties props;
    private final SmsHttpClient http;

    public HospitalSmsProvider(SmsProperties props, SmsHttpClient http) {
        this.props = props;
        this.http = http;
    }

    @Override
    public String name() {
        return "hospital";
    }

    @Override
    public String missingConfig() {
        String missing = SmsProviderSupport.missing(
                "SMS_HOSPITAL_URL", props.hospitalUrl);
        if (!SmsProviderSupport.trimToEmpty(props.hospitalSuccessJsonPath).isEmpty()
                && SmsProviderSupport.trimToEmpty(props.hospitalSuccessValue).isEmpty()) {
            missing = missing.isEmpty()
                    ? "SMS_HOSPITAL_SUCCESS_VALUE"
                    : missing + "、SMS_HOSPITAL_SUCCESS_VALUE";
        }
        return missing;
    }

    @Override
    public boolean configured() {
        return missingConfig().isEmpty();
    }

    @Override
    public SmsSendResult send(SmsMessage message) {
        SmsProviderSupport.requireConfigured("院内", missingConfig());
        SmsProviderSupport.requireHttpUrl(props.hospitalUrl, "院内");
        Map<String, String> headers = parseHeaders();
        String contentType = SmsProviderSupport.firstNonBlank(
                props.hospitalContentType, "application/json; charset=utf-8");
        headers.putIfAbsent("Content-Type", contentType);
        String body = renderBody(message, contentType);

        SmsHttpClient.Response resp;
        try {
            resp = http.execute(new SmsHttpClient.Request(
                    "POST", props.hospitalUrl.trim(), headers, body,
                    props.timeout()));
        } catch (SmsHttpClient.SmsHttpException e) {
            throw new ApiException(502, "院内" + e.getMessage());
        }
        String successPath =
                SmsProviderSupport.trimToEmpty(props.hospitalSuccessJsonPath);
        JsonNode root = null;
        if (!successPath.isEmpty()
                || !SmsProviderSupport.trimToEmpty(
                        props.hospitalMessageJsonPath).isEmpty()
                || !SmsProviderSupport.trimToEmpty(
                        props.hospitalMessageIdJsonPath).isEmpty()) {
            // 配置了 JSON 路径判定：响应必须是 JSON，解析失败如实 502 不猜成功。
            root = SmsProviderSupport.parseJson(resp.getBody(), "院内");
        }
        boolean success = resp.is2xx();
        String providerCode = null;
        if (success && !successPath.isEmpty()) {
            String actual = jsonPathValue(root, successPath);
            providerCode = actual;
            success = actual != null
                    && actual.equals(props.hospitalSuccessValue.trim());
        }
        if (success) {
            String messageId = root == null ? null : jsonPathValue(root,
                    SmsProviderSupport.trimToEmpty(
                            props.hospitalMessageIdJsonPath));
            return new SmsSendResult(name(), messageId, providerCode);
        }
        String detail = root == null ? null : SmsProviderSupport.safeMessage(
                jsonPathValue(root, SmsProviderSupport.trimToEmpty(
                        props.hospitalMessageJsonPath)), message);
        throw new ApiException(502, "院内短信平台发送失败（HTTP "
                + resp.getStatusCode()
                + (providerCode == null ? "" : "，状态 " + providerCode)
                + "）" + (detail == null ? "" : "：" + detail));
    }

    /** 请求头 JSON 解析：值须为字符串，头名合法、值无 CRLF（防注入）。 */
    private Map<String, String> parseHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        String raw = SmsProviderSupport.trimToEmpty(props.hospitalHeadersJson);
        if (raw.isEmpty()) return headers;
        JsonNode node;
        try {
            node = SmsProviderSupport.JSON.readTree(raw);
        } catch (Exception e) {
            throw new ApiException(501,
                    "院内短信请求头配置不合法（SMS_HOSPITAL_HEADERS_JSON 须为 JSON 对象）");
        }
        if (node == null || !node.isObject()) {
            throw new ApiException(501,
                    "院内短信请求头配置不合法（SMS_HOSPITAL_HEADERS_JSON 须为 JSON 对象）");
        }
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String name = field.getKey() == null ? "" : field.getKey().trim();
            JsonNode value = field.getValue();
            if (!HEADER_NAME.matcher(name).matches()
                    || value == null || !value.isTextual()
                    || value.asText().contains("\r")
                    || value.asText().contains("\n")) {
                throw new ApiException(501,
                        "院内短信请求头配置不合法（SMS_HOSPITAL_HEADERS_JSON）");
            }
            headers.put(name, value.asText());
        }
        return headers;
    }

    /** 渲染请求体模板：未知占位符 501；按 Content-Type 转义填充值。 */
    private String renderBody(SmsMessage message, String contentType) {
        String template = SmsProviderSupport.firstNonBlank(
                props.hospitalBodyTemplate, DEFAULT_BODY);
        Map<String, String> values = new LinkedHashMap<>();
        values.put("phone", message.getPhone());
        values.put("code", message.getCode());
        values.put("signName", props.hospitalSign());
        values.put("templateCode", props.hospitalTemplate());
        values.put("minutes", String.valueOf(message.getTtlMinutes()));
        values.put("purpose", message.getPurpose() == null
                ? "" : message.getPurpose());
        boolean json = contentType.toLowerCase().contains("json");
        boolean form = contentType.toLowerCase()
                .contains("application/x-www-form-urlencoded");
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            String value = values.get(key);
            if (value == null) {
                throw new ApiException(501,
                        "院内短信请求体模板含未知占位符 {{" + key
                                + "}}（SMS_HOSPITAL_BODY_TEMPLATE）");
            }
            String escaped = "minutes".equals(key) ? value
                    : json ? jsonEscape(value)
                    : form ? URLEncoder.encode(value, StandardCharsets.UTF_8)
                    : value;
            matcher.appendReplacement(out, Matcher.quoteReplacement(escaped));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String jsonEscape(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 取 JSON 路径标量值：段以 . 分隔，支持 name / name[index] / 纯数字下标。
     * 路径为空或取不到返回 null。
     */
    static String jsonPathValue(JsonNode root, String path) {
        if (root == null || path == null || path.isBlank()) return null;
        JsonNode current = root;
        for (String segment : path.trim().split("\\.")) {
            if (current == null) return null;
            String seg = segment.trim();
            if (seg.isEmpty()) return null;
            int bracket = seg.indexOf('[');
            String field = bracket < 0 ? seg : seg.substring(0, bracket);
            if (!field.isEmpty()) {
                if (field.matches("\\d+") && current.isArray()) {
                    int idx = Integer.parseInt(field);
                    current = idx < current.size() ? current.get(idx) : null;
                } else {
                    current = current.isObject() ? current.get(field) : null;
                }
            }
            while (bracket >= 0) {
                int close = seg.indexOf(']', bracket);
                if (close < 0 || current == null) return null;
                String indexText = seg.substring(bracket + 1, close).trim();
                if (!indexText.matches("\\d+") || !current.isArray()) return null;
                int idx = Integer.parseInt(indexText);
                current = idx < current.size() ? current.get(idx) : null;
                bracket = seg.indexOf('[', close);
            }
        }
        if (current == null || current.isNull()) return null;
        return current.isValueNode() ? current.asText() : null;
    }
}
