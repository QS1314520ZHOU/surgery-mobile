package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * 短信验证码统一层：生成 / 存储 / 过期 / 限流 / 校验都在自有库
 * {@code sms_verification_codes}，与具体 provider 解耦
 * （{@code sms.provider=aliyun|tencent|hospital|none}）。
 *
 * <ul>
 *   <li>验证码只存 PBKDF2 哈希（随机盐，6 位数字低熵不能存快哈希），
 *       手机号只存 SHA-256 哈希 + 脱敏号，全文不落库不进日志。</li>
 *   <li>限流按库内发送记录计数（多实例共享）：重发间隔、单号每小时/每天、
 *       单住院号每天、单来源每小时、全局每小时；发送失败也计数，
 *       防失败重试刷量。超限 429 且不调用平台（不产生费用）。</li>
 *   <li>新码发送成功后旧码失效；校验错误计次、超限作废；
 *       校验通过不立即消费，绑定成功后原子消费（身份核对失败可改对重试，
 *       与微信手机号票据退回口径一致）。</li>
 *   <li>provider=none 或未配置：发送/校验如实 501，不回退演示码。</li>
 * </ul>
 */
@Service
public class SmsVerificationService {

    static final String COLLECTION = "sms_verification_codes";
    static final String PURPOSE_PATIENT_BIND = "patient_bind";
    private static final int PBKDF2_ITERATIONS = 60_000;
    private static final long HOUR_MILLIS = 3600_000L;
    private static final long DAY_MILLIS = 24 * HOUR_MILLIS;

    private final MongoTemplate app;
    private final SmsProperties props;
    private final Map<String, SmsProvider> providers;
    private final LongSupplier clock;
    private final SecureRandom random = new SecureRandom();
    /** 发送串行化：限流计数+落库+调用平台在同一临界区，防并发双发（单实例）。 */
    private final Object sendLock = new Object();

    @Autowired
    public SmsVerificationService(@Qualifier("appTemplate") MongoTemplate appTemplate,
                                  SmsProperties props,
                                  List<SmsProvider> providers) {
        this(appTemplate, props, providers, System::currentTimeMillis);
    }

    SmsVerificationService(MongoTemplate app, SmsProperties props,
                           List<SmsProvider> providers, LongSupplier clock) {
        this.app = app;
        this.props = props;
        this.providers = new LinkedHashMap<>();
        if (providers != null) {
            for (SmsProvider provider : providers) {
                this.providers.put(provider.name(), provider);
            }
        }
        this.clock = clock;
    }

    /** 是否选了真实 provider（非 none）；选了但缺配置仍走真实路径报 501。 */
    public boolean hasSelectedProvider() {
        return !"none".equals(props.providerName());
    }

    /** 选中的 provider 是否配置齐全（none/未知 provider 为 false）。 */
    public boolean configured() {
        SmsProvider provider = providers.get(props.providerName());
        return provider != null && provider.configured();
    }

    public boolean codeRequired() {
        return props.codeRequired;
    }

    /** 平台配置公开状态（不含密钥/签名/模板值）。 */
    public Map<String, Object> publicStatus() {
        Map<String, Object> sms = new LinkedHashMap<>();
        sms.put("provider", props.providerName());
        sms.put("enabled", configured());
        sms.put("configured", configured());
        sms.put("codeRequired", props.codeRequired);
        sms.put("codeTtlMinutes", props.ttlMinutes());
        sms.put("resendIntervalSeconds", props.resendSeconds());
        return sms;
    }

    private SmsProvider requireProvider() {
        String name = props.providerName();
        if ("none".equals(name)) {
            throw new ApiException(501, "短信通道未配置，暂不能发送验证码");
        }
        SmsProvider provider = providers.get(name);
        if (provider == null) {
            throw new ApiException(501,
                    "短信 provider 配置不合法（SMS_PROVIDER 仅支持 aliyun/tencent/hospital/none）");
        }
        if (!provider.configured()) {
            throw new ApiException(501, "短信通道未配置：缺少 "
                    + provider.missingConfig());
        }
        return provider;
    }

    /**
     * 发送绑定验证码。调用方须先核对住院号/姓名/身份证后四位与 ORDB 一致，
     * 避免任意号码被刷短信。成功返回脱敏号与有效期，不回验证码。
     *
     * @param clientKey 来源标识（远端 IP），仅哈希后作限流键，不落明文
     */
    public Map<String, Object> sendBindCode(String visitID, String phone,
                                            String clientKey) {
        SmsProvider provider = requireProvider();
        String normalized = WechatService.normalizePhone(phone);
        if (normalized == null) {
            throw new IllegalArgumentException("请输入正确的手机号");
        }
        String visit = visitID == null ? "" : visitID.trim();
        String phoneHash = sha256(normalized);
        String clientHash = sha256(clientKey == null || clientKey.isBlank()
                ? "unknown" : clientKey.trim());
        synchronized (sendLock) {
            long now = clock.getAsLong();
            checkRateLimits(visit, phoneHash, clientHash, now);
            String code = String.format("%06d", random.nextInt(1_000_000));
            byte[] salt = new byte[16];
            random.nextBytes(salt);
            String id = UUID.randomUUID().toString();
            Document doc = new Document()
                    .append("_id", id)
                    .append("purpose", PURPOSE_PATIENT_BIND)
                    .append("visitID", visit)
                    .append("phoneHash", phoneHash)
                    .append("maskedPhone", WechatService.maskPhone(normalized))
                    .append("codeHash", hashCode(code, salt))
                    .append("codeSalt", Base64.getEncoder().encodeToString(salt))
                    .append("status", "sending")
                    .append("attempts", 0)
                    .append("provider", provider.name())
                    .append("clientHash", clientHash)
                    .append("createdAtMillis", now)
                    .append("createdAt", Instant.ofEpochMilli(now).toString())
                    .append("expiresAtMillis",
                            now + props.ttlMinutes() * 60_000L);
            app.getCollection(COLLECTION).insertOne(doc);
            SmsProvider.SmsSendResult result;
            try {
                result = provider.send(new SmsProvider.SmsMessage(
                        normalized, code, props.ttlMinutes(),
                        PURPOSE_PATIENT_BIND));
            } catch (RuntimeException e) {
                markFailed(id, e);
                throw e;
            }
            long updated = MongoWrites.modified(
                    app.getCollection(COLLECTION).updateOne(
                            new Document("_id", id).append("status", "sending"),
                            new Document("$set", new Document("status", "pending")
                                    .append("sentAtMillis", clock.getAsLong())
                                    .append("providerMessageId",
                                            result.getMessageId())
                                    .append("providerCode",
                                            result.getProviderCode()))));
            if (updated == 0) {
                throw new ApiException(502,
                        "短信已提交但验证码保存失败，请稍后重新获取");
            }
            // 新码生效后旧码作废：同一住院号+手机号只认最新一条。
            app.getCollection(COLLECTION).updateMany(
                    new Document("purpose", PURPOSE_PATIENT_BIND)
                            .append("visitID", visit)
                            .append("phoneHash", phoneHash)
                            .append("status", "pending")
                            .append("_id", new Document("$ne", id)),
                    new Document("$set", new Document("status", "invalidated")));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("maskedPhone", WechatService.maskPhone(normalized));
            out.put("expiresInSeconds", props.ttlMinutes() * 60);
            out.put("resendAfterSeconds", props.resendSeconds());
            out.put("provider", provider.name());
            return out;
        }
    }

    private void markFailed(String id, RuntimeException error) {
        try {
            String detail = error instanceof ApiException
                    ? error.getMessage() : "短信发送失败";
            app.getCollection(COLLECTION).updateOne(
                    new Document("_id", id),
                    new Document("$set", new Document("status", "failed")
                            .append("error", detail)));
        } catch (Exception ignored) {
            // 标记失败不掩盖原发送错误；记录保持 sending 也不会被校验通过。
        }
    }

    private void checkRateLimits(String visit, String phoneHash,
                                 String clientHash, long now) {
        int interval = props.resendSeconds();
        if (interval > 0) {
            long recent = count(Criteria.where("phoneHash").is(phoneHash)
                    .and("createdAtMillis").gt(now - interval * 1000L));
            if (recent > 0) {
                throw new ApiException(429,
                        "验证码发送过于频繁，请 " + interval + " 秒后再试");
            }
        }
        checkLimit("该手机号获取验证码次数已达上限，请稍后再试",
                count(Criteria.where("phoneHash").is(phoneHash)
                        .and("createdAtMillis").gte(now - HOUR_MILLIS)),
                props.maxPerPhonePerHour);
        checkLimit("该手机号今日获取验证码次数已达上限，请明天再试",
                count(Criteria.where("phoneHash").is(phoneHash)
                        .and("createdAtMillis").gte(now - DAY_MILLIS)),
                props.maxPerPhonePerDay);
        checkLimit("该住院号今日获取验证码次数已达上限，请明天再试",
                count(Criteria.where("visitID").is(visit)
                        .and("createdAtMillis").gte(now - DAY_MILLIS)),
                props.maxPerVisitPerDay);
        checkLimit("验证码发送过于频繁，请稍后再试",
                count(Criteria.where("clientHash").is(clientHash)
                        .and("createdAtMillis").gte(now - HOUR_MILLIS)),
                props.maxPerClientPerHour);
        checkLimit("验证码发送过于频繁，请稍后再试",
                count(Criteria.where("createdAtMillis").gte(now - HOUR_MILLIS)),
                props.maxGlobalPerHour);
    }

    private void checkLimit(String message, long count, int max) {
        if (max > 0 && count >= max) {
            throw new ApiException(429, message);
        }
    }

    private long count(Criteria criteria) {
        return app.count(new Query(criteria), COLLECTION);
    }

    /** 校验通过的验证码句柄：绑定成功后 consume 原子消费。 */
    static final class Verification {
        final String id;
        final String maskedPhone;

        Verification(String id, String maskedPhone) {
            this.id = id;
            this.maskedPhone = maskedPhone;
        }
    }

    /**
     * 校验验证码（不消费）：须与发送时的住院号+手机号一致、未过期、
     * 错误次数未超限。错误/过期抛 SecurityException（401 口径）。
     */
    public Verification verifyBindCode(String visitID, String phone, String code) {
        requireProvider();
        String normalized = WechatService.normalizePhone(phone);
        if (normalized == null) {
            throw new IllegalArgumentException("请输入正确的手机号");
        }
        String submitted = code == null ? "" : code.trim();
        if (!submitted.matches("\\d{6}")) {
            throw new IllegalArgumentException("短信验证码应为 6 位数字");
        }
        String visit = visitID == null ? "" : visitID.trim();
        List<Document> docs = app.find(new Query(new Criteria().andOperator(
                        Criteria.where("purpose").is(PURPOSE_PATIENT_BIND),
                        Criteria.where("visitID").is(visit),
                        Criteria.where("phoneHash").is(sha256(normalized)),
                        Criteria.where("status").is("pending"))),
                Document.class, COLLECTION);
        Document latest = null;
        if (docs != null) {
            for (Document doc : docs) {
                if (latest == null
                        || millis(doc.get("createdAtMillis"))
                                > millis(latest.get("createdAtMillis"))) {
                    latest = doc;
                }
            }
        }
        if (latest == null) {
            throw new SecurityException("验证码错误或已过期，请重新获取");
        }
        long now = clock.getAsLong();
        if (now > millis(latest.get("expiresAtMillis"))) {
            updateStatus(latest.getString("_id"), "expired");
            throw new SecurityException("验证码已过期，请重新获取");
        }
        int attempts = latest.get("attempts") instanceof Number
                ? ((Number) latest.get("attempts")).intValue() : 0;
        if (attempts >= props.maxAttempts()) {
            updateStatus(latest.getString("_id"), "invalidated");
            throw new SecurityException("验证码错误次数过多，请重新获取");
        }
        byte[] salt;
        try {
            salt = Base64.getDecoder().decode(
                    String.valueOf(latest.get("codeSalt")));
        } catch (Exception e) {
            throw new SecurityException("验证码错误或已过期，请重新获取");
        }
        boolean matches = MessageDigest.isEqual(
                hashCode(submitted, salt).getBytes(StandardCharsets.UTF_8),
                String.valueOf(latest.get("codeHash"))
                        .getBytes(StandardCharsets.UTF_8));
        if (!matches) {
            int next = attempts + 1;
            Document update = new Document("attempts", next);
            if (next >= props.maxAttempts()) {
                update.append("status", "invalidated");
            }
            app.getCollection(COLLECTION).updateOne(
                    new Document("_id", latest.getString("_id"))
                            .append("status", "pending"),
                    new Document("$set", update));
            throw new SecurityException(next >= props.maxAttempts()
                    ? "验证码错误次数过多，请重新获取" : "验证码错误");
        }
        return new Verification(latest.getString("_id"),
                latest.getString("maskedPhone"));
    }

    /** 绑定成功后原子消费验证码：并发/重复使用只有一方成功。 */
    public void consume(Verification verification) {
        if (verification == null) return;
        long consumed = MongoWrites.modified(
                app.getCollection(COLLECTION).updateOne(
                        new Document("_id", verification.id)
                                .append("status", "pending")
                                .append("expiresAtMillis", new Document(
                                        "$gte", clock.getAsLong())),
                        new Document("$set", new Document("status", "consumed")
                                .append("usedAtMillis", clock.getAsLong()))));
        if (consumed == 0) {
            throw new SecurityException("验证码已使用或已过期，请重新获取");
        }
    }

    private void updateStatus(String id, String status) {
        try {
            app.getCollection(COLLECTION).updateOne(
                    new Document("_id", id).append("status", "pending"),
                    new Document("$set", new Document("status", status)));
        } catch (Exception ignored) {
            // 状态标记失败不改变校验结论（过期/超限下次校验仍会拒绝）。
        }
    }

    private static long millis(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : 0L;
    }

    /** PBKDF2-HMAC-SHA256：6 位数字低熵，慢哈希 + 随机盐防库泄漏后离线穷举。 */
    static String hashCode(String code, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(code.toCharArray(), salt,
                    PBKDF2_ITERATIONS, 256);
            byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded();
            return Base64.getEncoder().encodeToString(hash);
        } catch (Exception e) {
            throw new IllegalStateException("验证码哈希失败");
        }
    }

    static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用");
        }
    }
}
