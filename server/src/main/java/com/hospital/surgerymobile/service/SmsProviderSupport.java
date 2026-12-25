package com.hospital.surgerymobile.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.security.LogSanitizer;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 三家短信 provider 共用：配置缺失清单、URL 校验、响应解析与报错脱敏。 */
final class SmsProviderSupport {

    static final ObjectMapper JSON = new ObjectMapper();

    private SmsProviderSupport() {
    }

    /** 收集缺失项：pairs 为 环境变量名, 值 交替出现。 */
    static String missing(String... nameValuePairs) {
        List<String> missing = new ArrayList<>();
        for (int i = 0; i + 1 < nameValuePairs.length; i += 2) {
            String value = nameValuePairs[i + 1];
            if (value == null || value.isBlank()) missing.add(nameValuePairs[i]);
        }
        return String.join("、", missing);
    }

    static void requireConfigured(String providerLabel, String missing) {
        if (missing != null && !missing.isBlank()) {
            throw new ApiException(501,
                    providerLabel + "短信未配置：缺少 " + missing);
        }
    }

    /**
     * 校验平台地址：仅 http/https、无 URL 内嵌凭据。
     * 阿里云/腾讯云默认 https；院内平台可为内网 http（院内网络内），
     * 由部署方负责网络隔离，代码不把令牌拼进 URL。
     */
    static URI requireHttpUrl(String url, String label) {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url.trim());
        } catch (Exception e) {
            throw new ApiException(501, label + "短信地址配置不合法");
        }
        String scheme = uri.getScheme() == null
                ? "" : uri.getScheme().toLowerCase();
        if ((!"https".equals(scheme) && !"http".equals(scheme))
                || uri.getHost() == null || uri.getUserInfo() != null) {
            throw new ApiException(501, label + "短信地址配置不合法");
        }
        return uri;
    }

    static JsonNode parseJson(String body, String label) {
        try {
            JsonNode node = JSON.readTree(body == null ? "" : body);
            if (node == null || !node.isObject()) {
                throw new ApiException(502, label + "短信响应异常");
            }
            return node;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(502, label + "短信响应解析失败");
        }
    }

    static String text(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) return null;
        JsonNode value = node.get(field);
        return value.isValueNode() ? value.asText() : null;
    }

    /**
     * 平台报错文案脱敏：先剔除本次验证码/手机号原文（平台 errmsg 可能回显），
     * 再过 LogSanitizer（密钥/令牌/手机号/身份证），截断防整段回显。
     */
    static String safeMessage(String raw, SmsProvider.SmsMessage message) {
        if (raw == null || raw.isBlank()) return null;
        String out = raw;
        if (message != null) {
            if (message.getCode() != null && !message.getCode().isEmpty()) {
                out = out.replace(message.getCode(), "***");
            }
            if (message.getPhone() != null && !message.getPhone().isEmpty()) {
                out = out.replace(message.getPhone(), "***");
                out = out.replace("+86" + message.getPhone(), "***");
            }
        }
        out = LogSanitizer.sanitize(out);
        if (out == null) return null;
        out = out.trim();
        return out.length() > 200 ? out.substring(0, 200) + "…" : out;
    }

    /** RFC3986 百分号编码（阿里云 RPC 签名口径：空格 %20、* %2A、~ 不编码）。 */
    static String percentEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    static String firstNonBlank(String preferred, String fallback) {
        if (preferred != null && !preferred.isBlank()) return preferred.trim();
        return fallback == null ? "" : fallback.trim();
    }
}
