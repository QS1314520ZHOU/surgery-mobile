package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.security.LogSanitizer;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 微信小程序后端：登录换 openid、账号绑定、手机号快速验证、订阅消息发送。
 *
 * <p>患者端/医护端两套小程序、两套配置（application.yml platform.wechat.patient/staff，
 * 密钥只走环境变量）。未启用/缺密钥如实报 501，绝不伪造 openid 或发送成功。
 * ORDB 只读；写入仅自有库 wechat_bindings / wechat_bind_tickets /
 * wechat_phone_tickets / wechat_send_logs / audit_logs。
 * session_key 不下发、不落库、不写日志；AppSecret/access_token 不进日志与发送记录；
 * 手机号全文不落库、不进日志（票据只存哈希与脱敏号）。</p>
 */
@Service
public class WechatService {

    public static final String APP_PATIENT = "patient";
    public static final String APP_STAFF = "staff";

    static final long BIND_TICKET_TTL_MILLIS = 10 * 60 * 1000L;
    /** 微信手机号验证票据有效期（与 bindTicket 一致）。 */
    static final long PHONE_TICKET_TTL_MILLIS = 10 * 60 * 1000L;
    /** 手机号换取限流窗口与上限（换取按次计费，防刷；院内 NAT 出口共享 IP，上限从宽）。 */
    static final long PHONE_RATE_WINDOW_MILLIS = 10 * 60 * 1000L;
    static final int PHONE_RATE_MAX_PER_CLIENT = 30;
    static final int PHONE_RATE_MAX_GLOBAL = 600;
    /** access_token 提前刷新余量。 */
    static final long TOKEN_REFRESH_MARGIN_MILLIS = 60 * 1000L;

    private static final String JSCODE2SESSION_URL =
            "https://api.weixin.qq.com/sns/jscode2session";
    private static final String TOKEN_URL =
            "https://api.weixin.qq.com/cgi-bin/token";
    private static final String SUBSCRIBE_SEND_URL =
            "https://api.weixin.qq.com/cgi-bin/message/subscribe/send";
    private static final String PHONE_NUMBER_URL =
            "https://api.weixin.qq.com/wxa/business/getuserphonenumber";

    /** 单个小程序的配置。 */
    static final class AppConfig {
        final boolean enabled;
        final String appId;
        final String appSecret;
        final List<String> templates;
        final Map<String, String> namedTemplates;

        AppConfig(boolean enabled, String appId, String appSecret,
                  String templatesCsv, Map<String, String> namedTemplates) {
            this.enabled = enabled;
            this.appId = trimToEmpty(appId);
            this.appSecret = trimToEmpty(appSecret);
            this.templates = parseCsv(templatesCsv);
            this.namedTemplates = new LinkedHashMap<>();
            if (namedTemplates != null) {
                namedTemplates.forEach((k, v) -> {
                    if (v != null && !v.isBlank()) {
                        this.namedTemplates.put(k, v.trim());
                        if (!this.templates.contains(v.trim())) {
                            this.templates.add(v.trim());
                        }
                    }
                });
            }
        }

        boolean configured() {
            return !appId.isEmpty() && !appSecret.isEmpty();
        }

        boolean ready() {
            return enabled && configured();
        }

        private static String trimToEmpty(String s) {
            return s == null ? "" : s.trim();
        }

        private static List<String> parseCsv(String csv) {
            List<String> list = new ArrayList<>();
            if (csv != null) {
                for (String t : csv.split(",")) {
                    if (!t.isBlank() && !list.contains(t.trim())) list.add(t.trim());
                }
            }
            return list;
        }
    }

    private static final class CachedToken {
        final String token;
        final long expiresAtMillis;

        CachedToken(String token, long expiresAtMillis) {
            this.token = token;
            this.expiresAtMillis = expiresAtMillis;
        }
    }

    private final MongoTemplate app;
    private final WechatHttpClient http;
    private final PatientService patientService;
    private final StaffService staffService;
    private final Map<String, AppConfig> configs;
    private final LongSupplier clock;
    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final ConcurrentHashMap<String, CachedToken> tokenCache =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> tokenLocks =
            new ConcurrentHashMap<>();
    /** 手机号换取限流计数（进程内单实例兜底，多实例靠网关；键为来源哈希，不存 IP 明文）。 */
    private final ConcurrentHashMap<String, long[]> phoneRate =
            new ConcurrentHashMap<>();

    @Autowired
    public WechatService(
            @Qualifier("appTemplate") MongoTemplate appTemplate,
            WechatHttpClient http,
            PatientService patientService,
            StaffService staffService,
            @Value("${platform.wechat.patient.enabled:false}") boolean patientEnabled,
            @Value("${platform.wechat.patient.app-id:}") String patientAppId,
            @Value("${platform.wechat.patient.app-secret:}") String patientAppSecret,
            @Value("${platform.wechat.patient.subscribe-templates:}") String patientTemplates,
            @Value("${platform.wechat.patient.template-consult-reply:}") String patientTplConsult,
            @Value("${platform.wechat.patient.template-schedule-change:}") String patientTplSchedule,
            @Value("${platform.wechat.patient.template-followup:}") String patientTplFollowup,
            @Value("${platform.wechat.staff.enabled:false}") boolean staffEnabled,
            @Value("${platform.wechat.staff.app-id:}") String staffAppId,
            @Value("${platform.wechat.staff.app-secret:}") String staffAppSecret,
            @Value("${platform.wechat.staff.subscribe-templates:}") String staffTemplates,
            @Value("${platform.wechat.staff.template-consult-reply:}") String staffTplConsult,
            @Value("${platform.wechat.staff.template-schedule-change:}") String staffTplSchedule,
            @Value("${platform.wechat.staff.template-followup:}") String staffTplFollowup) {
        this(appTemplate, http, patientService, staffService,
                buildConfigs(patientEnabled, patientAppId, patientAppSecret,
                        patientTemplates, patientTplConsult, patientTplSchedule,
                        patientTplFollowup,
                        staffEnabled, staffAppId, staffAppSecret,
                        staffTemplates, staffTplConsult, staffTplSchedule,
                        staffTplFollowup),
                System::currentTimeMillis);
    }

    /** 单测构造：注入假 HTTP、配置与时钟。 */
    WechatService(@Qualifier("appTemplate") MongoTemplate appTemplate, WechatHttpClient http,
                  PatientService patientService, StaffService staffService,
                  Map<String, AppConfig> configs, LongSupplier clock) {
        this.app = appTemplate;
        this.http = http;
        this.patientService = patientService;
        this.staffService = staffService;
        this.configs = configs;
        this.clock = clock;
    }

    private static Map<String, AppConfig> buildConfigs(
            boolean pEnabled, String pId, String pSecret, String pTpls,
            String pConsult, String pSchedule, String pFollowup,
            boolean sEnabled, String sId, String sSecret, String sTpls,
            String sConsult, String sSchedule, String sFollowup) {
        Map<String, AppConfig> map = new LinkedHashMap<>();
        Map<String, String> pNamed = new LinkedHashMap<>();
        pNamed.put(WechatTemplates.KEY_CONSULT_REPLY, pConsult);
        pNamed.put(WechatTemplates.KEY_SCHEDULE_CHANGE, pSchedule);
        pNamed.put(WechatTemplates.KEY_FOLLOWUP, pFollowup);
        map.put(APP_PATIENT, new AppConfig(pEnabled, pId, pSecret, pTpls, pNamed));
        Map<String, String> sNamed = new LinkedHashMap<>();
        sNamed.put(WechatTemplates.KEY_CONSULT_REPLY, sConsult);
        sNamed.put(WechatTemplates.KEY_SCHEDULE_CHANGE, sSchedule);
        sNamed.put(WechatTemplates.KEY_FOLLOWUP, sFollowup);
        map.put(APP_STAFF, new AppConfig(sEnabled, sId, sSecret, sTpls, sNamed));
        return map;
    }

    // ---------- 配置 ----------

    static String normalizeApp(String appName) {
        if (appName == null || appName.isBlank()) return APP_PATIENT;
        String a = appName.trim().toLowerCase();
        if (!APP_PATIENT.equals(a) && !APP_STAFF.equals(a)) {
            throw new IllegalArgumentException("app 仅支持 patient/staff");
        }
        return a;
    }

    private AppConfig config(String appName) {
        return configs.get(normalizeApp(appName));
    }

    /** platform/config 返回内容：不含 AppSecret（也不回 AppID）。 */
    public Map<String, Object> publicConfig(String appName) {
        String name = normalizeApp(appName);
        AppConfig cfg = config(name);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("app", name);
        out.put("wechatMiniEnabled", cfg.ready());
        out.put("enabled", cfg.ready());
        out.put("configured", cfg.configured());
        out.put("subscribeTemplates", new ArrayList<>(cfg.templates));
        // 手机号快速验证仅患者端：与登录共用 patient 配置（企业认证主体才有接口权限）。
        out.put("phoneNumberEnabled", APP_PATIENT.equals(name) && cfg.ready());
        out.put("note", cfg.ready()
                ? "小程序登录与订阅消息已启用（模板字段需与院方模板核对）"
                : "待院方提供小程序 AppID/AppSecret 与订阅消息模板后启用");
        return out;
    }

    private AppConfig requireReady(String appName) {
        return requireReady(appName, "小程序登录");
    }

    private AppConfig requireReady(String appName, String feature) {
        AppConfig cfg = config(appName);
        if (!cfg.enabled) {
            throw new ApiException(501,
                    feature + "未启用：待院方提供小程序 AppID/AppSecret 后启用");
        }
        if (!cfg.configured()) {
            throw new ApiException(501,
                    feature + "未配置：缺少 AppID/AppSecret 环境变量");
        }
        return cfg;
    }

    // ---------- 登录与绑定 ----------

    /**
     * wx.login code 换 openid 后查绑定：
     * 已绑定返回现有会话 token（患者 bindings / 医护 staff_sessions 机制）；
     * 未绑定返回 needBind + 一次性 bindTicket（10 分钟，服务端只存哈希）。
     * openid/session_key 不下发前端。
     */
    public Map<String, Object> login(String appName, String code) {
        String name = normalizeApp(appName);
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("缺少 wx.login code");
        }
        AppConfig cfg = requireReady(name);
        String openid = jscode2session(cfg, code.trim());

        Document binding = app.findOne(new Query(new Criteria().andOperator(
                        Criteria.where("app").is(name),
                        Criteria.where("openid").is(openid),
                        Criteria.where("status").is("active"))),
                Document.class, "wechat_bindings");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("app", name);
        if (binding != null) {
            Map<String, Object> session = APP_PATIENT.equals(name)
                    ? patientService.issueSessionForVisit(binding.getString("visitID"))
                    : staffService.issueSessionForStaff(binding.getString("staffId"));
            out.put("needBind", false);
            out.putAll(session);
            audit("wechat_login_bound", name, subjectOf(binding));
            return out;
        }

        String ticket = newTicket();
        long now = clock.getAsLong();
        app.getCollection("wechat_bind_tickets").insertOne(new Document()
                .append("_id", sha256(ticket))
                .append("app", name)
                .append("openid", openid)
                .append("used", false)
                .append("createdAt", Instant.ofEpochMilli(now).toString())
                .append("expiresAtMillis", now + BIND_TICKET_TTL_MILLIS));
        out.put("needBind", true);
        out.put("bindTicket", ticket);
        out.put("expiresInSeconds", BIND_TICKET_TTL_MILLIS / 1000);
        return out;
    }

    private String jscode2session(AppConfig cfg, String code) {
        String url = JSCODE2SESSION_URL
                + "?appid=" + enc(cfg.appId)
                + "&secret=" + enc(cfg.appSecret)
                + "&js_code=" + enc(code)
                + "&grant_type=authorization_code";
        JsonNode node = callWechat(() -> http.get(url), "登录换取 openid");
        String openid = text(node, "openid");
        if (openid == null || openid.isBlank()) {
            throw new ApiException(502, "微信登录未返回 openid，请重试");
        }
        // session_key 仅在响应中出现：不下发、不落库、不写日志，直接丢弃。
        return openid;
    }


    // ---------- 微信手机号快速验证（仅患者端） ----------

    /**
     * getPhoneNumber 一次性 code 换手机号（wxa/business/getuserphonenumber，
     * 用 patient 配置与 access_token 缓存；企业认证主体才有权限，按次计费）。
     *
     * <p>成功返回手机号（供前端回填，用户本人授权号码）+ 脱敏号 + 一次性
     * phoneTicket（10 分钟，服务端只存哈希与脱敏号，全文不落库不进日志）。
     * 绑定时服务端核销票据才算已验证、免短信验证码；前端自报手机号/标记不采信。
     * 未启用/缺密钥如实 501 不调用微信；微信 errcode 502；超限流 429。</p>
     *
     * @param clientKey 来源标识（远端 IP），仅哈希后作限流键，不落库不记日志
     */
    public Map<String, Object> getPhoneNumber(String code, String clientKey) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("缺少手机号授权 code");
        }
        String c = code.trim();
        if (c.length() > 128 || !c.matches("[A-Za-z0-9_\\-]+")) {
            throw new IllegalArgumentException("手机号授权 code 不合法");
        }
        requireReady(APP_PATIENT, "微信手机号验证");
        checkPhoneRate(clientKey);
        String phone = fetchPhoneNumber(c, true);
        String masked = maskPhone(phone);
        String ticket = newTicket();
        long now = clock.getAsLong();
        app.getCollection("wechat_phone_tickets").insertOne(new Document()
                .append("_id", sha256(ticket))
                .append("app", APP_PATIENT)
                .append("maskedPhone", masked)
                .append("used", false)
                .append("createdAt", Instant.ofEpochMilli(now).toString())
                .append("expiresAtMillis", now + PHONE_TICKET_TTL_MILLIS));
        audit("wechat_phone_verified", APP_PATIENT, masked);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("phoneNumber", phone);
        out.put("maskedPhone", masked);
        out.put("phoneVerified", true);
        out.put("phoneTicket", ticket);
        out.put("expiresInSeconds", PHONE_TICKET_TTL_MILLIS / 1000);
        return out;
    }

    private String fetchPhoneNumber(String code, boolean retryOnTokenError) {
        String token = accessToken(APP_PATIENT);
        String payload;
        try {
            payload = json.writeValueAsString(Map.of("code", code));
        } catch (Exception e) {
            throw new ApiException(502, "微信手机号验证请求组装失败");
        }
        String body;
        try {
            body = http.postJson(PHONE_NUMBER_URL + "?access_token=" + enc(token),
                    payload);
        } catch (WechatHttpClient.WechatHttpException e) {
            throw new ApiException(502, "微信手机号验证失败：" + e.getMessage());
        }
        JsonNode node = parse(body, "手机号验证");
        int errcode = node.hasNonNull("errcode")
                ? node.get("errcode").asInt(0) : 0;
        if ((errcode == 40001 || errcode == 42001) && retryOnTokenError) {
            // access_token 失效：清缓存重拉后重试一次（code 未被消费才可重试；
            // 若微信已消费 code，重试会如实返回 errcode，前端重新授权即可）。
            tokenCache.remove(APP_PATIENT);
            return fetchPhoneNumber(code, false);
        }
        if (errcode != 0) {
            String errmsg = LogSanitizer.sanitize(text(node, "errmsg"));
            throw new ApiException(502, "微信手机号验证失败 errcode=" + errcode
                    + (errmsg == null ? "" : "：" + errmsg));
        }
        JsonNode info = node.get("phone_info");
        String pure = info == null ? null : text(info, "purePhoneNumber");
        if (pure == null || pure.isBlank()) {
            pure = info == null ? null : text(info, "phoneNumber");
        }
        String phone = normalizePhone(pure);
        if (phone == null) {
            throw new ApiException(502, "微信未返回有效手机号，请重试或改用短信验证码");
        }
        return phone;
    }

    /** 归一为大陆 11 位手机号（去 +86/86 前缀）；不合法返回 null，不回显原文。 */
    static String normalizePhone(String raw) {
        if (raw == null) return null;
        String d = raw.trim().replaceAll("[\\s\\-]", "");
        if (d.startsWith("+86")) d = d.substring(3);
        else if (d.startsWith("86") && d.length() == 13) d = d.substring(2);
        return d.matches("1[3-9]\\d{9}") ? d : null;
    }

    /** 手机号脱敏：138****1234。 */
    static String maskPhone(String phone) {
        if (phone == null || phone.length() != 11) return "***";
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }

    /**
     * 绑定前核销手机号票据：原子标记 used（并发只有一方成功），
     * 返回脱敏号。无效/过期/已用抛 IllegalArgumentException。
     * 绑定身份核对失败时调用方 releasePhoneTicket 退回，用户改对信息可重试，
     * 不必重新授权（避免重复计费）；进程中断则票据作废，重新授权即可。
     */
    public String claimPhoneTicket(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            throw new IllegalArgumentException("缺少手机号验证票据");
        }
        String t = ticket.trim();
        if (t.length() > 128) {
            throw new IllegalArgumentException("手机号验证票据不合法");
        }
        Document doc = app.findOne(
                new Query(Criteria.where("_id").is(sha256(t))),
                Document.class, "wechat_phone_tickets");
        if (doc == null) {
            throw new IllegalArgumentException("手机号验证已失效，请重新获取或改用短信验证码");
        }
        if (!APP_PATIENT.equals(doc.getString("app"))) {
            throw new IllegalArgumentException("手机号验证票据与小程序不匹配");
        }
        if (Boolean.TRUE.equals(doc.getBoolean("used"))) {
            throw new IllegalArgumentException("手机号验证已使用，请重新获取或改用短信验证码");
        }
        Object exp = doc.get("expiresAtMillis");
        long expires = exp instanceof Number ? ((Number) exp).longValue() : 0L;
        if (clock.getAsLong() > expires) {
            throw new IllegalArgumentException("手机号验证已过期，请重新获取或改用短信验证码");
        }
        long claimed = MongoWrites.modified(
                app.getCollection("wechat_phone_tickets").updateOne(
                        new Document("_id", doc.getString("_id"))
                                .append("used", false)
                                .append("expiresAtMillis",
                                        new Document("$gte", clock.getAsLong())),
                        new Document("$set", new Document("used", true)
                                .append("usedAt",
                                        Instant.ofEpochMilli(clock.getAsLong())
                                                .toString()))));
        if (claimed == 0) {
            throw new IllegalArgumentException("手机号验证已使用，请重新获取或改用短信验证码");
        }
        String masked = doc.getString("maskedPhone");
        return masked == null || masked.isBlank() ? "***" : masked;
    }

    /** 绑定失败退回票据（尽力而为，失败不掩盖原绑定错误）。 */
    public void releasePhoneTicket(String ticket) {
        if (ticket == null || ticket.isBlank()) return;
        try {
            app.getCollection("wechat_phone_tickets").updateOne(
                    new Document("_id", sha256(ticket.trim()))
                            .append("used", true),
                    new Document("$set", new Document("used", false))
                            .append("$unset", new Document("usedAt", "")));
        } catch (Exception ignored) {
            // 退回失败：票据保持已用，用户重新授权即可。
        }
    }

    /** 换取限流：单来源与全局双上限，窗口内计数；超限 429 且不调用微信。 */
    private void checkPhoneRate(String clientKey) {
        long now = clock.getAsLong();
        String key = sha256(clientKey == null || clientKey.isBlank()
                ? "unknown" : clientKey.trim());
        if (phoneRate.size() > 10_000) {
            phoneRate.entrySet().removeIf(
                    e -> now - e.getValue()[0] > PHONE_RATE_WINDOW_MILLIS);
        }
        countPhoneAttempt(key, PHONE_RATE_MAX_PER_CLIENT, now);
        countPhoneAttempt("__global__", PHONE_RATE_MAX_GLOBAL, now);
    }

    private void countPhoneAttempt(String key, int max, long now) {
        long[] state = phoneRate.computeIfAbsent(key, k -> new long[]{now, 0});
        synchronized (state) {
            if (now - state[0] > PHONE_RATE_WINDOW_MILLIS) {
                state[0] = now;
                state[1] = 0;
            }
            if (state[1] >= max) {
                throw new ApiException(429, "手机号获取过于频繁，请稍后再试或改用短信验证码");
            }
            state[1]++;
        }
    }

    /**
     * 绑定接口（患者 /bind、医护 /login）成功后带 bindTicket 调用：
     * 校验一次性票据并写 wechat_bindings。票据无效/过期/已用抛 IllegalArgumentException。
     */
    public Map<String, Object> completeBind(String ticket, String appName,
                                            String subjectId) {
        String name = normalizeApp(appName);
        if (ticket == null || ticket.isBlank()) {
            throw new IllegalArgumentException("缺少 bindTicket");
        }
        if (subjectId == null || subjectId.isBlank()) {
            throw new IllegalArgumentException("缺少绑定主体");
        }
        Document doc = app.findOne(
                new Query(Criteria.where("_id").is(sha256(ticket.trim()))),
                Document.class, "wechat_bind_tickets");
        if (doc == null) throw new IllegalArgumentException("绑定票据无效，请重新微信登录");
        if (!name.equals(doc.getString("app"))) {
            throw new IllegalArgumentException("绑定票据与小程序不匹配");
        }
        if (Boolean.TRUE.equals(doc.getBoolean("used"))) {
            throw new IllegalArgumentException("绑定票据已使用，请重新微信登录");
        }
        Object exp = doc.get("expiresAtMillis");
        long expires = exp instanceof Number ? ((Number) exp).longValue() : 0L;
        if (clock.getAsLong() > expires) {
            throw new IllegalArgumentException("绑定票据已过期，请重新微信登录");
        }
        String openid = doc.getString("openid");
        String now = Instant.ofEpochMilli(clock.getAsLong()).toString();
        // 先原子核销票据再写绑定：并发使用同一票据只有一方能绑定，
        // 中途失败票据也不再可重放（原先写绑定后才标记 used，可并发双绑）。
        long claimed = MongoWrites.modified(
                app.getCollection("wechat_bind_tickets").updateOne(
                        new Document("_id", doc.getString("_id"))
                                .append("used", false)
                                .append("expiresAtMillis",
                                        new Document("$gte", clock.getAsLong())),
                        new Document("$set", new Document("used", true)
                                .append("usedAt", now))));
        if (claimed == 0) {
            throw new IllegalArgumentException("绑定票据已使用，请重新微信登录");
        }
        // 同一 openid / 同一主体旧绑定失效，避免串号。
        String subjectField = APP_PATIENT.equals(name) ? "visitID" : "staffId";
        app.getCollection("wechat_bindings").deleteMany(new Document("app", name)
                .append("openid", openid));
        app.getCollection("wechat_bindings").deleteMany(new Document("app", name)
                .append(subjectField, subjectId.trim()));
        Document binding = new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("app", name)
                .append("openid", openid)
                .append("status", "active")
                .append("boundAt", now);
        binding.append(subjectField, subjectId.trim());
        if (!MongoWrites.insertIdempotent(
                app.getCollection("wechat_bindings"), binding)) {
            // 并发绑定同一 openid/主体撞唯一索引：清掉冲突绑定后重试一次。
            app.getCollection("wechat_bindings").deleteMany(
                    new Document("app", name).append("openid", openid));
            app.getCollection("wechat_bindings").deleteMany(
                    new Document("app", name)
                            .append(subjectField, subjectId.trim()));
            binding.append("_id", UUID.randomUUID().toString());
            app.getCollection("wechat_bindings").insertOne(binding);
        }
        audit("wechat_bind", name, subjectId.trim());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("app", name);
        out.put("wechatBound", true);
        return out;
    }

    /** 患者解绑时同步失效微信绑定。 */
    public void unbindPatient(String visitID) {
        if (visitID == null || visitID.isBlank()) return;
        long deleted = MongoWrites.deleted(app.getCollection("wechat_bindings")
                .deleteMany(new Document("app", APP_PATIENT)
                        .append("visitID", visitID.trim())));
        if (deleted > 0) audit("wechat_unbind", APP_PATIENT, visitID.trim());
    }

    /** 医护解绑微信（统一认证接入前预留）。 */
    public void unbindStaff(String staffId) {
        if (staffId == null || staffId.isBlank()) return;
        long deleted = MongoWrites.deleted(app.getCollection("wechat_bindings")
                .deleteMany(new Document("app", APP_STAFF)
                        .append("staffId", staffId.trim())));
        if (deleted > 0) audit("wechat_unbind", APP_STAFF, staffId.trim());
    }

    private String subjectOf(Document binding) {
        String v = binding.getString("visitID");
        return v != null ? v : binding.getString("staffId");
    }

    // ---------- access_token ----------

    /** 获取 access_token：缓存复用，过期前 60 秒刷新，同 app 并发只拉一次。 */
    String accessToken(String appName) {
        String name = normalizeApp(appName);
        AppConfig cfg = requireReady(name);
        CachedToken cached = tokenCache.get(name);
        if (cached != null
                && cached.expiresAtMillis - clock.getAsLong()
                        > TOKEN_REFRESH_MARGIN_MILLIS) {
            return cached.token;
        }
        Object lock = tokenLocks.computeIfAbsent(name, k -> new Object());
        synchronized (lock) {
            cached = tokenCache.get(name);
            if (cached != null
                    && cached.expiresAtMillis - clock.getAsLong()
                            > TOKEN_REFRESH_MARGIN_MILLIS) {
                return cached.token;
            }
            String url = TOKEN_URL
                    + "?grant_type=client_credential"
                    + "&appid=" + enc(cfg.appId)
                    + "&secret=" + enc(cfg.appSecret);
            JsonNode node = callWechat(() -> http.get(url), "获取 access_token");
            String token = text(node, "access_token");
            if (token == null || token.isBlank()) {
                throw new ApiException(502, "微信未返回 access_token");
            }
            long expiresIn = node.hasNonNull("expires_in")
                    ? node.get("expires_in").asLong(7200) : 7200;
            if (expiresIn <= 0) expiresIn = 7200;
            tokenCache.put(name, new CachedToken(token,
                    clock.getAsLong() + expiresIn * 1000L));
            return token;
        }
    }

    // ---------- 订阅消息发送 ----------

    /**
     * 发送订阅消息。未启用/缺密钥抛 501（不伪造成功）；
     * 微信返回 errcode != 0 时返回 sent=false 并记日志，不抛异常打断主流程由调用方决定。
     * 日志 wechat_send_logs 不记 secret/token 全文与 data 值。
     */
    public Map<String, Object> sendSubscribe(String appName, String openid,
                                             String templateId, String page,
                                             Map<String, String> data) {
        String name = normalizeApp(appName);
        requireReady(name);
        if (openid == null || openid.isBlank()) {
            throw new IllegalArgumentException("缺少 openid");
        }
        if (templateId == null || templateId.isBlank()) {
            throw new IllegalArgumentException("缺少订阅消息模板 ID");
        }
        Map<String, Object> result = doSend(name, openid.trim(),
                templateId.trim(), page, data, true);
        logSend(name, openid.trim(), templateId.trim(), page, data, result);
        return result;
    }

    private Map<String, Object> doSend(String name, String openid,
                                       String templateId, String page,
                                       Map<String, String> data,
                                       boolean retryOnTokenError) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            String token = accessToken(name);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("touser", openid);
            body.put("template_id", templateId);
            if (page != null && !page.isBlank()) body.put("page", page.trim());
            Map<String, Object> dataNode = new LinkedHashMap<>();
            if (data != null) {
                data.forEach((k, v) -> dataNode.put(k,
                        Map.of("value", v == null ? "" : v)));
            }
            body.put("data", dataNode);
            String payload = json.writeValueAsString(body);
            JsonNode node = parse(http.postJson(
                    SUBSCRIBE_SEND_URL + "?access_token=" + enc(token), payload),
                    "发送订阅消息");
            int errcode = node.hasNonNull("errcode")
                    ? node.get("errcode").asInt(0) : 0;
            if ((errcode == 40001 || errcode == 42001) && retryOnTokenError) {
                // access_token 失效：清缓存重拉后重试一次，不轰炸。
                tokenCache.remove(name);
                return doSend(name, openid, templateId, page, data, false);
            }
            out.put("sent", errcode == 0);
            out.put("errcode", errcode);
            out.put("errmsg", LogSanitizer.sanitize(text(node, "errmsg")));
            if (errcode != 0) {
                out.put("reason", "微信返回 errcode=" + errcode);
            }
            return out;
        } catch (ApiException e) {
            out.put("sent", false);
            out.put("errcode", e.getCode());
            out.put("reason", e.getMessage());
            return out;
        } catch (Exception e) {
            out.put("sent", false);
            out.put("reason", "订阅消息发送失败（网络/解析）");
            return out;
        }
    }

    private void logSend(String name, String openid, String templateId,
                         String page, Map<String, String> data,
                         Map<String, Object> result) {
        try {
            Document doc = new Document()
                    .append("_id", UUID.randomUUID().toString())
                    .append("app", name)
                    .append("openidMasked", mask(openid))
                    .append("templateId", templateId)
                    .append("page", LogSanitizer.sanitize(page))
                    .append("dataKeys", data == null
                            ? List.of() : new ArrayList<>(data.keySet()))
                    .append("status", Boolean.TRUE.equals(result.get("sent"))
                            ? "success" : "failed")
                    .append("errcode", result.get("errcode"))
                    .append("errmsg", LogSanitizer.sanitizeValue(result.get("errmsg")))
                    .append("reason", LogSanitizer.sanitizeValue(result.get("reason")))
                    .append("createdAt",
                            Instant.ofEpochMilli(clock.getAsLong()).toString());
            app.getCollection("wechat_send_logs").insertOne(doc);
        } catch (Exception ignored) {
            // 日志落库失败不影响主流程。
        }
    }

    // ---------- 触发点（配置齐全才发，失败只记日志） ----------

    /** 患者留言回复提醒（已接入医护回复流程）。 */
    public Map<String, Object> notifyConsultReply(String visitID) {
        return notifyPatient(visitID, WechatTemplates.KEY_CONSULT_REPLY,
                "pages/consult/index",
                WechatTemplates.consultReplyData(
                        Instant.ofEpochMilli(clock.getAsLong())));
    }

    /** 排班变更确认提醒：服务方法就绪，触发时机待模板字段与变更事件口径确认。 */
    public Map<String, Object> notifyScheduleChange(String visitID,
                                                    String planTimeText) {
        return notifyPatient(visitID, WechatTemplates.KEY_SCHEDULE_CHANGE,
                "pages/messages/index",
                WechatTemplates.scheduleChangeData(planTimeText));
    }

    /** 随访提醒：服务方法就绪，定时触发待模板字段与发送时点确认。 */
    public Map<String, Object> notifyFollowupReminder(String visitID,
                                                      String dueText) {
        return notifyPatient(visitID, WechatTemplates.KEY_FOLLOWUP,
                "pages/followup/index",
                WechatTemplates.followupData(dueText));
    }

    private Map<String, Object> notifyPatient(String visitID, String templateKey,
                                              String page,
                                              Map<String, String> data) {
        Map<String, Object> out = new LinkedHashMap<>();
        AppConfig cfg = config(APP_PATIENT);
        if (!cfg.ready()) {
            out.put("sent", false);
            out.put("skipped", true);
            out.put("reason", "小程序订阅消息未启用/未配置");
            return out;
        }
        String templateId = cfg.namedTemplates.get(templateKey);
        if (templateId == null || templateId.isBlank()) {
            out.put("sent", false);
            out.put("skipped", true);
            out.put("reason", "未配置模板 " + templateKey);
            return out;
        }
        Document binding = visitID == null ? null
                : app.findOne(new Query(new Criteria().andOperator(
                        Criteria.where("app").is(APP_PATIENT),
                        Criteria.where("visitID").is(visitID.trim()),
                        Criteria.where("status").is("active"))),
                Document.class, "wechat_bindings");
        if (binding == null || binding.getString("openid") == null) {
            out.put("sent", false);
            out.put("skipped", true);
            out.put("reason", "患者未绑定微信");
            return out;
        }
        return sendSubscribe(APP_PATIENT, binding.getString("openid"),
                templateId, page, data);
    }

    // ---------- 工具 ----------

    private interface HttpCall {
        String run();
    }

    /** 调用微信并校验 errcode：非 0 抛 502（带 errcode/errmsg，不带密钥）。 */
    private JsonNode callWechat(HttpCall call, String what) {
        String body;
        try {
            body = call.run();
        } catch (WechatHttpClient.WechatHttpException e) {
            throw new ApiException(502, "微信" + what + "失败：" + e.getMessage());
        }
        JsonNode node = parse(body, what);
        int errcode = node.hasNonNull("errcode")
                ? node.get("errcode").asInt(0) : 0;
        if (errcode != 0) {
            String errmsg = LogSanitizer.sanitize(text(node, "errmsg"));
            throw new ApiException(502, "微信" + what + "失败 errcode=" + errcode
                    + (errmsg == null ? "" : "：" + errmsg));
        }
        return node;
    }

    private JsonNode parse(String body, String what) {
        try {
            JsonNode node = json.readTree(body == null ? "" : body);
            if (node == null || !node.isObject()) {
                throw new ApiException(502, "微信" + what + "响应异常");
            }
            return node;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(502, "微信" + what + "响应解析失败");
        }
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    private String newTicket() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用");
        }
    }

    static String mask(String openid) {
        if (openid == null || openid.length() <= 6) return "***";
        return openid.substring(0, 3) + "***"
                + openid.substring(openid.length() - 3);
    }

    private void audit(String action, String appName, String subject) {
        try {
            app.getCollection("audit_logs").insertOne(new Document()
                    .append("_id", UUID.randomUUID().toString())
                    .append("action", action)
                    .append("app", appName)
                    .append("subject", subject)
                    .append("createdAt",
                            Instant.ofEpochMilli(clock.getAsLong()).toString()));
        } catch (Exception ignored) {
            // 审计失败不阻断登录/绑定主流程（完整审计待上线整改）。
        }
    }
}
