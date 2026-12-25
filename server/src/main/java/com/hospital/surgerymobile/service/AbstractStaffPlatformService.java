package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.security.LogSanitizer;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * 医护端第三方平台适配基类（企业微信 / 钉钉）。
 *
 * <p>共用：配置校验（未启用/缺密钥如实 501，绝不伪造身份或发送成功）、
 * access_token 缓存（过期前 60s 刷新、并发只拉一次、失效重试一次）、
 * 一次性 bindTicket（10 分钟，服务端只存哈希，带 platform 字段）、
 * platform_bindings 绑定（platform+externalId+staffId，防串号）、
 * platform_send_logs 发送日志（externalId 脱敏，不记 secret/token 全文与正文）。
 * 各平台只实现换码、取 token、发消息三件事。密钥只走环境变量，不落日志。
 * ORDB 只读；写入仅自有库 platform_bindings / platform_bind_tickets /
 * platform_send_logs / audit_logs。</p>
 */
public abstract class AbstractStaffPlatformService {

    static final long BIND_TICKET_TTL_MILLIS = 10 * 60 * 1000L;
    static final long TOKEN_REFRESH_MARGIN_MILLIS = 60 * 1000L;

    /** 平台配置：secret 只来自环境变量。 */
    static final class Config {
        final boolean enabled;
        final String corpId;
        final String appKey;   // 企业微信无此项（用 corpId+secret），钉钉为 AppKey
        final String secret;
        final String agentId;

        Config(boolean enabled, String corpId, String appKey,
               String secret, String agentId) {
            this.enabled = enabled;
            this.corpId = trim(corpId);
            this.appKey = trim(appKey);
            this.secret = trim(secret);
            this.agentId = trim(agentId);
        }

        private static String trim(String s) {
            return s == null ? "" : s.trim();
        }
    }

    protected final MongoTemplate app;
    protected final WechatHttpClient http;
    protected final StaffService staffService;
    protected final Config config;
    protected final LongSupplier clock;
    protected final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final Object tokenLock = new Object();
    private volatile String cachedToken;
    private volatile long tokenExpiresAtMillis;

    protected AbstractStaffPlatformService(@Qualifier("appTemplate") MongoTemplate appTemplate,
                                           WechatHttpClient http,
                                           StaffService staffService,
                                           Config config, LongSupplier clock) {
        this.app = appTemplate;
        this.http = http;
        this.staffService = staffService;
        this.config = config;
        this.clock = clock;
    }

    /** 平台标识：wecom / dingtalk。 */
    public abstract String platform();

    /** 平台中文名（报错与文档用）。 */
    protected abstract String displayName();

    /** 登录所需配置是否齐全（不含 agentId，发送时另行校验）。 */
    protected abstract boolean loginConfigured();

    /** 用一次性 code 换平台用户 ID（企业微信 userid / 钉钉 userid）。 */
    protected abstract String exchangeCode(String code);

    /** 向平台拉取新 access_token，返回 {token, expiresInSeconds}。 */
    protected abstract TokenResult fetchToken();

    /** 发送一条消息，返回平台 errcode（0 成功）与 errmsg；token 失效 errcode 由基类重试。 */
    protected abstract SendResult doSend(String accessToken, String externalId,
                                         String title, String content, String url);

    /** token 失效类 errcode（触发清缓存重试一次）。 */
    protected abstract boolean isTokenInvalid(int errcode);

    protected static final class TokenResult {
        final String token;
        final long expiresInSeconds;

        TokenResult(String token, long expiresInSeconds) {
            this.token = token;
            this.expiresInSeconds = expiresInSeconds;
        }
    }

    protected static final class SendResult {
        final int errcode;
        final String errmsg;

        SendResult(int errcode, String errmsg) {
            this.errcode = errcode;
            this.errmsg = errmsg;
        }
    }

    // ---------- 配置 ----------

    public boolean ready() {
        return config.enabled && loginConfigured();
    }

    /** platform/config 中的本平台状态：不含 secret（corpId/agentId 为公开标识，前端免登需要）。 */
    public Map<String, Object> publicStatus() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", ready());
        out.put("configured", loginConfigured());
        out.put("corpId", config.corpId.isEmpty() ? null : config.corpId);
        out.put("agentId", config.agentId.isEmpty() ? null : config.agentId);
        out.put("note", ready()
                ? displayName() + "医护免登与消息推送已启用"
                : "待院方提供" + displayName() + "应用参数后启用");
        return out;
    }

    protected Config requireReady() {
        if (!config.enabled) {
            throw new ApiException(501, displayName()
                    + "未启用：待院方提供应用参数后启用");
        }
        if (!loginConfigured()) {
            throw new ApiException(501, displayName()
                    + "未配置：缺少应用参数环境变量");
        }
        return config;
    }

    // ---------- 登录与绑定 ----------

    /**
     * code 换平台 userid 后查绑定：已绑定发医护会话（staff_sessions 机制）；
     * 未绑定返回 needBind + 一次性 bindTicket，前端走医护 /login 并带票据完成绑定。
     * externalId 不下发前端。
     */
    public Map<String, Object> login(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("缺少" + displayName() + "免登 code");
        }
        requireReady();
        String externalId = exchangeCode(code.trim());

        Document binding = app.findOne(new Query(new Criteria().andOperator(
                        Criteria.where("platform").is(platform()),
                        Criteria.where("externalId").is(externalId),
                        Criteria.where("status").is("active"))),
                Document.class, "platform_bindings");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("platform", platform());
        if (binding != null) {
            out.put("needBind", false);
            out.putAll(staffService.issueSessionForStaff(
                    binding.getString("staffId")));
            audit("platform_login_bound", binding.getString("staffId"));
            return out;
        }
        String ticket = newTicket();
        long now = clock.getAsLong();
        app.getCollection("platform_bind_tickets").insertOne(new Document()
                .append("_id", sha256(ticket))
                .append("platform", platform())
                .append("externalId", externalId)
                .append("used", false)
                .append("createdAt", Instant.ofEpochMilli(now).toString())
                .append("expiresAtMillis", now + BIND_TICKET_TTL_MILLIS));
        out.put("needBind", true);
        out.put("bindTicket", ticket);
        out.put("expiresInSeconds", BIND_TICKET_TTL_MILLIS / 1000);
        return out;
    }

    /**
     * 医护 /login 成功后带 bindTicket 调用。
     * 票据不属于本平台（查无此票）返回 null，交由其他平台/微信继续尝试；
     * 票据属于本平台但已用/过期抛 IllegalArgumentException。
     */
    public Map<String, Object> tryCompleteBind(String ticket, String staffId) {
        if (ticket == null || ticket.isBlank()
                || staffId == null || staffId.isBlank()) {
            return null;
        }
        Document doc = app.findOne(
                new Query(Criteria.where("_id").is(sha256(ticket.trim()))),
                Document.class, "platform_bind_tickets");
        if (doc == null || !platform().equals(doc.getString("platform"))) {
            return null;
        }
        if (Boolean.TRUE.equals(doc.getBoolean("used"))) {
            throw new IllegalArgumentException("绑定票据已使用，请重新"
                    + displayName() + "免登");
        }
        Object exp = doc.get("expiresAtMillis");
        long expires = exp instanceof Number ? ((Number) exp).longValue() : 0L;
        if (clock.getAsLong() > expires) {
            throw new IllegalArgumentException("绑定票据已过期，请重新"
                    + displayName() + "免登");
        }
        String externalId = doc.getString("externalId");
        String now = Instant.ofEpochMilli(clock.getAsLong()).toString();
        // 先原子核销票据再写绑定：并发使用同一票据只有一方能绑定，
        // 中途失败票据也不再可重放（原先写绑定后才标记 used，可并发双绑）。
        long claimed = MongoWrites.modified(
                app.getCollection("platform_bind_tickets").updateOne(
                        new Document("_id", doc.getString("_id"))
                                .append("used", false)
                                .append("expiresAtMillis",
                                        new Document("$gte", clock.getAsLong())),
                        new Document("$set", new Document("used", true)
                                .append("usedAt", now))));
        if (claimed == 0) {
            throw new IllegalArgumentException("绑定票据已使用，请重新"
                    + displayName() + "免登");
        }
        // 同一 externalId / 同一 staffId 旧绑定失效，避免串号。
        app.getCollection("platform_bindings").deleteMany(
                new Document("platform", platform())
                        .append("externalId", externalId));
        app.getCollection("platform_bindings").deleteMany(
                new Document("platform", platform())
                        .append("staffId", staffId.trim()));
        Document binding = new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("platform", platform())
                .append("externalId", externalId)
                .append("staffId", staffId.trim())
                .append("status", "active")
                .append("boundAt", now);
        if (!MongoWrites.insertIdempotent(
                app.getCollection("platform_bindings"), binding)) {
            // 并发绑定同一 externalId/staffId 撞唯一索引：清冲突后重试一次。
            app.getCollection("platform_bindings").deleteMany(
                    new Document("platform", platform())
                            .append("externalId", externalId));
            app.getCollection("platform_bindings").deleteMany(
                    new Document("platform", platform())
                            .append("staffId", staffId.trim()));
            binding.append("_id", UUID.randomUUID().toString());
            app.getCollection("platform_bindings").insertOne(binding);
        }
        audit("platform_bind", staffId.trim());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("platform", platform());
        out.put("platformBound", true);
        return out;
    }

    /** 医护解绑本平台（统一认证接入前预留）。 */
    public void unbindStaff(String staffId) {
        if (staffId == null || staffId.isBlank()) return;
        long deleted = MongoWrites.deleted(app.getCollection("platform_bindings")
                .deleteMany(new Document("platform", platform())
                        .append("staffId", staffId.trim())));
        if (deleted > 0) audit("platform_unbind", staffId.trim());
    }

    // ---------- access_token ----------

    /** 获取 access_token：缓存复用，过期前 60 秒刷新，并发只拉一次。 */
    protected String accessToken() {
        requireReady();
        if (cachedToken != null
                && tokenExpiresAtMillis - clock.getAsLong()
                        > TOKEN_REFRESH_MARGIN_MILLIS) {
            return cachedToken;
        }
        synchronized (tokenLock) {
            if (cachedToken != null
                    && tokenExpiresAtMillis - clock.getAsLong()
                            > TOKEN_REFRESH_MARGIN_MILLIS) {
                return cachedToken;
            }
            TokenResult result = fetchToken();
            if (result.token == null || result.token.isBlank()) {
                throw new ApiException(502, displayName() + "未返回 access_token");
            }
            long expiresIn = result.expiresInSeconds > 0
                    ? result.expiresInSeconds : 7200;
            cachedToken = result.token;
            tokenExpiresAtMillis = clock.getAsLong() + expiresIn * 1000L;
            return cachedToken;
        }
    }

    private void invalidateToken() {
        synchronized (tokenLock) {
            cachedToken = null;
            tokenExpiresAtMillis = 0L;
        }
    }

    // ---------- 消息推送 ----------

    /**
     * 给已绑定医护推送一条消息。未启用/缺参数/未绑定返回 skipped（不伪造成功）；
     * 平台 errcode 非 0 返回 sent=false。结果写 platform_send_logs（脱敏）。
     * 失败不抛异常，调用方主流程不受影响。
     */
    public Map<String, Object> notifyStaff(String staffId, String title,
                                           String content, String url) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("platform", platform());
        if (!ready()) {
            out.put("sent", false);
            out.put("skipped", true);
            out.put("reason", displayName() + "未启用/未配置");
            return out;
        }
        if (config.agentId.isEmpty()) {
            out.put("sent", false);
            out.put("skipped", true);
            out.put("reason", displayName() + "未配置 agent-id，无法发送应用消息");
            return out;
        }
        Document binding = staffId == null ? null
                : app.findOne(new Query(new Criteria().andOperator(
                        Criteria.where("platform").is(platform()),
                        Criteria.where("staffId").is(staffId.trim()),
                        Criteria.where("status").is("active"))),
                Document.class, "platform_bindings");
        if (binding == null || binding.getString("externalId") == null) {
            out.put("sent", false);
            out.put("skipped", true);
            out.put("reason", "医护未绑定" + displayName());
            return out;
        }
        String externalId = binding.getString("externalId");
        Map<String, Object> result = sendWithRetry(externalId, title, content, url, true);
        logSend(externalId, staffId.trim(), title, result);
        out.putAll(result);
        return out;
    }

    private Map<String, Object> sendWithRetry(String externalId, String title,
                                              String content, String url,
                                              boolean retryOnTokenError) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            SendResult r = doSend(accessToken(), externalId, title, content, url);
            if (isTokenInvalid(r.errcode) && retryOnTokenError) {
                invalidateToken();
                return sendWithRetry(externalId, title, content, url, false);
            }
            out.put("sent", r.errcode == 0);
            out.put("errcode", r.errcode);
            out.put("errmsg", LogSanitizer.sanitize(r.errmsg));
            if (r.errcode != 0) {
                out.put("reason", displayName() + "返回 errcode=" + r.errcode);
            }
            return out;
        } catch (ApiException e) {
            out.put("sent", false);
            out.put("errcode", e.getCode());
            out.put("reason", e.getMessage());
            return out;
        } catch (Exception e) {
            out.put("sent", false);
            out.put("reason", displayName() + "消息发送失败（网络/解析）");
            return out;
        }
    }

    private void logSend(String externalId, String staffId, String title,
                         Map<String, Object> result) {
        try {
            app.getCollection("platform_send_logs").insertOne(new Document()
                    .append("_id", UUID.randomUUID().toString())
                    .append("platform", platform())
                    .append("externalIdMasked", mask(externalId))
                    .append("staffId", staffId)
                    .append("title", LogSanitizer.sanitize(title))
                    .append("status", Boolean.TRUE.equals(result.get("sent"))
                            ? "success" : "failed")
                    .append("errcode", result.get("errcode"))
                    .append("errmsg", LogSanitizer.sanitizeValue(result.get("errmsg")))
                    .append("reason", LogSanitizer.sanitizeValue(result.get("reason")))
                    .append("createdAt",
                            Instant.ofEpochMilli(clock.getAsLong()).toString()));
        } catch (Exception ignored) {
            // 日志落库失败不影响主流程。
        }
    }

    // ---------- 工具 ----------

    protected interface HttpCall {
        String run();
    }

    /** 调用平台并校验 errcode：非 0 抛 502（带 errcode/errmsg，不带密钥）。 */
    protected JsonNode callPlatform(HttpCall call, String what) {
        String body;
        try {
            body = call.run();
        } catch (WechatHttpClient.WechatHttpException e) {
            throw new ApiException(502, displayName() + what + "失败："
                    + e.getMessage());
        }
        JsonNode node = parse(body, what);
        int errcode = node.hasNonNull("errcode")
                ? node.get("errcode").asInt(0) : 0;
        if (errcode != 0) {
            String errmsg = LogSanitizer.sanitize(text(node, "errmsg"));
            throw new ApiException(502, displayName() + what + "失败 errcode="
                    + errcode + (errmsg == null ? "" : "：" + errmsg));
        }
        return node;
    }

    protected JsonNode parse(String body, String what) {
        try {
            JsonNode node = json.readTree(body == null ? "" : body);
            if (node == null || !node.isObject()) {
                throw new ApiException(502, displayName() + what + "响应异常");
            }
            return node;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(502, displayName() + what + "响应解析失败");
        }
    }

    protected static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    protected static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    private String newTicket() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String s) {
        return WechatService.sha256(s);
    }

    static String mask(String externalId) {
        return WechatService.mask(externalId);
    }

    private void audit(String action, String staffId) {
        try {
            app.getCollection("audit_logs").insertOne(new Document()
                    .append("_id", UUID.randomUUID().toString())
                    .append("action", action)
                    .append("platform", platform())
                    .append("subject", staffId)
                    .append("createdAt",
                            Instant.ofEpochMilli(clock.getAsLong()).toString()));
        } catch (Exception ignored) {
            // 审计失败不阻断登录/绑定主流程（完整审计待上线整改）。
        }
    }
}
