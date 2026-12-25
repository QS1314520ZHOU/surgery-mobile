package com.hospital.surgerymobile.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 可选大模型层统一封装（配置驱动，默认关闭）。
 *
 * 原则：
 * - 未启用 / 未配置 / 调用失败一律返回 empty，由调用方回退现有模板、
 *   检索或固定映射；绝不伪造模型结果。
 * - 仅院方批准的本地/内网模型：base-url 为公网地址时默认拒绝启用，
 *   须显式 ai.allow-external-endpoint=true（院方批准后）才放行；
 *   真实病历不得发往未经批准的外部模型服务。
 * - 模型只做基于给定资料的整理/润色/意图解析，不自动医疗决策；
 *   各场景的 prompt 限定与白名单校验在调用方。
 * - api-key 仅经环境变量注入，不写日志、不回显。
 *
 * 兼容旧配置 surgery.help.ai-enabled / surgery.help.model（本地 Ollama）。
 */
@Service
public class LlmService {

    static final int MAX_PROMPT_CHARS = 20000;
    static final int MAX_OUTPUT_CHARS = 4000;

    private final ObjectMapper json;
    private final LlmHttpClient http;
    private final boolean enabled;
    private final String provider;
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final int timeoutSeconds;
    private final boolean allowExternal;

    @Autowired
    public LlmService(ObjectMapper json, LlmHttpClient http,
                      @Value("${ai.enabled:false}") boolean enabled,
                      @Value("${ai.provider:ollama}") String provider,
                      @Value("${ai.base-url:http://127.0.0.1:11434}") String baseUrl,
                      @Value("${ai.model:qwen2.5:7b}") String model,
                      @Value("${ai.api-key:}") String apiKey,
                      @Value("${ai.timeout-seconds:30}") int timeoutSeconds,
                      @Value("${ai.allow-external-endpoint:false}") boolean allowExternal,
                      @Value("${surgery.help.ai-enabled:false}") boolean legacyEnabled,
                      @Value("${surgery.help.model:qwen2.5:7b}") String legacyModel) {
        this.json = json;
        this.http = http;
        // 旧开关开启且新配置未开启时，按本地 Ollama 兼容启用
        boolean legacy = legacyEnabled && !enabled;
        this.enabled = enabled || legacy;
        this.provider = legacy ? "ollama" : normalizeProvider(provider);
        this.baseUrl = trimSlash(legacy ? "http://127.0.0.1:11434" : baseUrl);
        this.model = legacy ? legacyModel : model;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.timeoutSeconds = normalizeTimeout(timeoutSeconds);
        this.allowExternal = allowExternal;
    }

    /** 测试/回退用构造。 */
    LlmService(ObjectMapper json, LlmHttpClient http, boolean enabled, String provider,
               String baseUrl, String model, String apiKey, int timeoutSeconds,
               boolean allowExternal) {
        this.json = json;
        this.http = http;
        this.enabled = enabled;
        this.provider = normalizeProvider(provider);
        this.baseUrl = trimSlash(baseUrl);
        this.model = model;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.timeoutSeconds = normalizeTimeout(timeoutSeconds);
        this.allowExternal = allowExternal;
    }

    /** 完全关闭的实例：各场景回退模板/检索/固定映射。 */
    public static LlmService disabled() {
        return new LlmService(new ObjectMapper(), null, false, "ollama",
                "http://127.0.0.1:11434", "", "", 30, false);
    }

    /** 是否可用：已启用、模型已配置、端点在数据边界内。 */
    public boolean isEnabled() {
        return enabled && http != null && model != null && !model.isBlank()
                && baseUrl != null && !baseUrl.isBlank()
                && (allowExternal || isLocalOrPrivateEndpoint(baseUrl));
    }

    public String model() {
        return model;
    }

    public String provider() {
        return provider;
    }

    /**
     * 生成文本。未启用/参数非法/网络失败/响应为空均返回 empty，
     * 调用方据此回退，不抛异常、不伪造。
     */
    public Optional<String> generate(String prompt) {
        if (!isEnabled() || prompt == null || prompt.isBlank()
                || prompt.length() > MAX_PROMPT_CHARS) {
            return Optional.empty();
        }
        try {
            String text = "openai-compatible".equals(provider)
                    ? generateOpenAi(prompt) : generateOllama(prompt);
            if (text == null || text.isBlank()) return Optional.empty();
            text = text.trim();
            if (text.length() > MAX_OUTPUT_CHARS) {
                text = text.substring(0, MAX_OUTPUT_CHARS);
            }
            return Optional.of(text);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private String generateOllama(String prompt) throws Exception {
        String payload = json.writeValueAsString(Map.of(
                "model", model, "prompt", prompt, "stream", false));
        String body = http.postJson(baseUrl + "/api/generate", payload,
                Map.of(), timeoutSeconds);
        JsonNode node = json.readTree(body).path("response");
        return node.isMissingNode() || node.isNull() ? null : node.asText();
    }

    private String generateOpenAi(String prompt) throws Exception {
        String payload = json.writeValueAsString(Map.of(
                "model", model,
                "messages", List.of(Map.of("role", "user", "content", prompt)),
                "temperature", 0));
        Map<String, String> headers = apiKey.isEmpty()
                ? Map.of() : Map.of("Authorization", "Bearer " + apiKey);
        String url = baseUrl.endsWith("/v1")
                ? baseUrl + "/chat/completions"
                : baseUrl + "/v1/chat/completions";
        String body = http.postJson(url, payload, headers, timeoutSeconds);
        JsonNode node = json.readTree(body)
                .path("choices").path(0).path("message").path("content");
        return node.isMissingNode() || node.isNull() ? null : node.asText();
    }

    /** 超时钳制 [1,120] 秒：配置误填超大值时不无限占用请求线程。 */
    static int normalizeTimeout(int timeoutSeconds) {
        if (timeoutSeconds <= 0) return 30;
        return Math.min(120, timeoutSeconds);
    }

    int timeoutSeconds() {
        return timeoutSeconds;
    }

    private static String normalizeProvider(String provider) {
        String p = provider == null ? "" : provider.trim().toLowerCase();
        return "openai-compatible".equals(p) || "openai".equals(p)
                ? "openai-compatible" : "ollama";
    }

    private static String trimSlash(String url) {
        if (url == null) return null;
        String u = url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    /**
     * 端点是否为本地/内网：localhost、回环、私有网段、.local/.internal
     * 或无点内网主机名。公网域名/IP 返回 false。
     */
    static boolean isLocalOrPrivateEndpoint(String url) {
        try {
            String host = URI.create(url).getHost();
            if (host == null || host.isBlank()) return false;
            host = host.toLowerCase();
            if (host.equals("localhost") || host.equals("::1")
                    || host.endsWith(".local") || host.endsWith(".internal")
                    || host.endsWith(".lan") || !host.contains(".")) {
                return true;
            }
            String[] parts = host.split("\\.");
            if (parts.length == 4) {
                int[] n = new int[4];
                for (int i = 0; i < 4; i++) n[i] = Integer.parseInt(parts[i]);
                return n[0] == 127 || n[0] == 10
                        || (n[0] == 172 && n[1] >= 16 && n[1] <= 31)
                        || (n[0] == 192 && n[1] == 168)
                        || (n[0] == 169 && n[1] == 254);
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }
}
