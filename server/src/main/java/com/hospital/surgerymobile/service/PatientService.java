package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.BindRequest;
import com.hospital.surgerymobile.security.LoginThrottle;
import com.hospital.surgerymobile.security.SessionExpiry;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 病人端：绑定、手术列表、进度、宣教、消息。 */
@Service
public class PatientService {

    private final MongoTemplate ordb;
    private final MongoTemplate app;
    private final ProgressService progress;
    private final KnowledgeService knowledge;
    private final String mockCode;
    private final boolean demoSmsEnabled;
    private final SmsVerificationService sms;
    private final LoginThrottle throttle = new LoginThrottle();

    /** 患者绑定 token 有效期（小时），默认 30 天，院方确认后调整。 */
    @Value("${surgery.session.patient-ttl-hours:720}")
    private long patientTtlHours = 720;

    @org.springframework.beans.factory.annotation.Autowired
    public PatientService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                          ProgressService progress, KnowledgeService knowledge,
                          SmsVerificationService sms,
                          @Value("${surgery.mock-sms-code:}") String mockCode,
                          @Value("${surgery.demo-sms-enabled:false}")
                          boolean demoSmsEnabled) {
        this.ordb = ordbTemplate;
        this.app = appTemplate;
        this.progress = progress;
        this.knowledge = knowledge;
        this.sms = sms;
        this.mockCode = mockCode == null ? "" : mockCode.trim();
        this.demoSmsEnabled = demoSmsEnabled;
    }

    /** 兼容旧构造（测试/手工装配）：无真实短信通道。 */
    public PatientService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                          ProgressService progress, KnowledgeService knowledge,
                          String mockCode, boolean demoSmsEnabled) {
        this(ordbTemplate, appTemplate, progress, knowledge, null,
                mockCode, demoSmsEnabled);
    }

    /** 兼容旧构造（测试/手工装配）：演示验证码默认关闭。 */
    public PatientService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                          ProgressService progress, KnowledgeService knowledge,
                          String mockCode) {
        this(ordbTemplate, appTemplate, progress, knowledge, mockCode, false);
    }

    /** 演示验证码是否可用：开关开启且配置了演示码才返回 demoCode。 */
    boolean demoSmsActive() {
        return demoSmsEnabled && !mockCode.isEmpty();
    }

    public Map<String, Object> sendSms(BindRequest req) {
        return sendSms(req, null);
    }

    /**
     * 发送短信验证码。
     *
     * <p>选了真实 provider（sms.provider=aliyun/tencent/hospital）时走
     * {@link SmsVerificationService}：先核对住院号/姓名/身份证后四位与
     * ORDB 一致（防任意号码刷短信），再生成验证码落自有库并经平台发送；
     * 缺配置如实 501、平台失败 502、超限流 429，不回退演示码。
     * provider=none 时仅显式开启演示开关才返回 demoCode（本地联调），
     * 默认关闭如实 501，不伪造已发送。</p>
     *
     * @param clientKey 来源标识（远端 IP），仅哈希后作限流键
     */
    public Map<String, Object> sendSms(BindRequest req, String clientKey) {
        validateBindIdentity(req);
        if (sms != null && sms.hasSelectedProvider()) {
            if (req.getPhone() == null || req.getPhone().isBlank()) {
                throw new IllegalArgumentException("请输入手机号");
            }
            requireSmsIdentityMatch(req);
            return sms.sendBindCode(req.getVisitID().trim(),
                    req.getPhone(), clientKey);
        }
        if (!demoSmsActive()) {
            throw new ApiException(501, "短信通道未配置，暂不能发送验证码");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("maskedPhone", "1**********（演示环境不发送真实短信）");
        m.put("demoCode", mockCode);
        return m;
    }

    /**
     * 真实短信发送前身份核对：住院号+姓名须匹配 ORDB 手术记录；
     * 记录有身份证号时后四位必填且须匹配（与绑定口径一致），
     * 无身份证号存量记录以住院号+姓名为准。只读 ORDB。
     */
    private void requireSmsIdentityMatch(BindRequest req) {
        String visitID = req.getVisitID().trim();
        throttle.check(visitID);
        List<Document> ops = ordb.find(
                new Query(Criteria.where("visitID").is(visitID)).limit(100),
                Document.class, "operation");
        String last4 = req.getIdCardLast4() == null
                ? "" : req.getIdCardLast4().trim();
        if (ops != null) {
            for (Document op : ops) {
                Document patient = op.get("patient", Document.class);
                if (patient == null) continue;
                if (!req.getName().trim().equals(patient.getString("name"))) {
                    continue;
                }
                String socialId = patient.getString("socialId");
                if (socialId == null || socialId.isBlank()) return;
                if (!last4.isEmpty() && socialId.toUpperCase()
                        .endsWith(last4.toUpperCase())) {
                    return;
                }
            }
        }
        throttle.recordFailure(visitID);
        throw new SecurityException(
                "未找到匹配的住院手术记录，请核对住院号/姓名/身份证后四位");
    }

    /** 绑定身份字段校验：sendSms 与 bind 共用，空/超长直接 400。 */
    private static void validateBindIdentity(BindRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("缺少绑定信息");
        }
        if (req.getVisitID() == null || req.getVisitID().trim().isEmpty()) {
            throw new IllegalArgumentException("请输入住院号");
        }
        if (req.getVisitID().trim().length() > 64) {
            throw new IllegalArgumentException("住院号不合法");
        }
        if (req.getName() == null || req.getName().trim().isEmpty()) {
            throw new IllegalArgumentException("请输入姓名");
        }
        if (req.getName().trim().length() > 50) {
            throw new IllegalArgumentException("姓名不合法");
        }
        String last4 = req.getIdCardLast4() == null ? "" : req.getIdCardLast4().trim();
        if (!last4.isEmpty() && !last4.matches("[0-9]{3}[0-9Xx]")) {
            throw new IllegalArgumentException("身份证后四位不合法");
        }
        if (req.getPhone() != null && req.getPhone().trim().length() > 20) {
            throw new IllegalArgumentException("手机号不合法");
        }
    }

    public Map<String, Object> bind(BindRequest req) {
        return bind(req, null);
    }

    /**
     * @param wechatMaskedPhone 微信手机号快速验证已由服务端核销票据时传入脱敏号
     *                          （免短信验证码）；null 表示未走微信手机号。
     *                          住院号/姓名/身份证后四位核对不因此免除：
     *                          ORDB 有身份证号时后四位仍强制匹配。
     */
    public Map<String, Object> bind(BindRequest req, String wechatMaskedPhone) {
        validateBindIdentity(req);
        boolean phoneVerified = wechatMaskedPhone != null
                && !wechatMaskedPhone.isBlank();
        String smsCode = req.getSmsCode() == null ? "" : req.getSmsCode().trim();
        if (smsCode.length() > 12) {
            throw new IllegalArgumentException("验证码不合法");
        }
        if (phoneVerified && !smsCode.isEmpty()) {
            throw new IllegalArgumentException(
                    "已通过微信手机号验证，无需再填短信验证码");
        }
        boolean realSms = sms != null && sms.hasSelectedProvider();
        SmsVerificationService.Verification smsVerification = null;
        if (realSms && !phoneVerified && sms.codeRequired()
                && smsCode.isEmpty()) {
            throw new IllegalArgumentException("请输入短信验证码");
        }
        if (!smsCode.isEmpty()) {
            if (realSms) {
                // 真实通道：校验自有库验证码（绑定住院号+手机号、未过期、
                // 错误计次）；校验通过不立即消费，绑定成功后原子消费，
                // 身份核对失败改对信息可重试。演示码在此不生效。
                if (req.getPhone() == null || req.getPhone().isBlank()) {
                    throw new IllegalArgumentException("请输入手机号");
                }
                smsVerification = sms.verifyBindCode(
                        req.getVisitID().trim(), req.getPhone(), smsCode);
            } else if (!demoSmsActive()) {
                // 无短信通道时不能校验验证码：如实 501，不接受任意验证码。
                // 未传验证码时以身份证后四位为身份证明（见下方 idOk）。
                throw new ApiException(501, "短信通道未配置，暂不能校验验证码");
            } else if (!smsCode.equals(mockCode)) {
                throw new SecurityException("验证码错误");
            }
        }
        boolean smsVerified = smsVerification != null;

        String visitID = req.getVisitID().trim();
        throttle.check(visitID);
        List<Document> ops = ordb.find(
                new Query(Criteria.where("visitID").is(visitID))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC,
                                "createTime"))
                        .limit(100),
                Document.class,
                "operation");
        Document match = null;
        String last4 = req.getIdCardLast4() == null ? "" : req.getIdCardLast4().trim();
        for (Document op : ops) {
            Document patient = op.get("patient", Document.class);
            if (patient == null) continue;
            String name = patient.getString("name");
            String socialId = patient.getString("socialId");
            boolean nameOk = req.getName().trim().equals(name);
            // 身份证明：ORDB 有身份证号时必须提供后四位且匹配，仅住院号+姓名
            // 不足以绑定（姓名/住院号可见于腕带与等候大屏），微信手机号
            // 已验证也不免除后四位；无身份证号的存量记录才允许以已校验的
            // 短信验证码或微信已验证手机号兜底（演示码不算生产证明；
            // 微信手机号只证明号码归属、未与 ORDB 联系电话比对——ORDB
            // 联系电话字段口径待院方确认，确认后应加比对，见上线阻断清单）。
            boolean idOk = socialId != null && !socialId.isBlank()
                    ? !last4.isEmpty()
                            && socialId.toUpperCase().endsWith(last4.toUpperCase())
                    : phoneVerified || smsVerified
                            || (!realSms && demoSmsActive()
                                    && !smsCode.isEmpty());
            if (nameOk && idOk) {
                match = op;
                break;
            }
        }
        if (match == null) {
            throttle.recordFailure(visitID);
            throw new SecurityException("未找到匹配的住院手术记录，请核对住院号/姓名/身份证后四位");
        }
        throttle.recordSuccess(visitID);
        if (smsVerification != null) {
            // 身份核对通过后才消费验证码（失败不消费、可改对重试）。
            sms.consume(smsVerification);
        }

        Document patient = match.get("patient", Document.class);
        String token = UUID.randomUUID().toString().replace("-", "");
        Document binding = new Document()
                .append("token", token)
                .append("visitID", visitID)
                .append("patientID", match.getString("patientID"))
                .append("name", patient.getString("name"))
                .append("createdAt", Instant.now().toString())
                .append("expiresAt", SessionExpiry.expiresAt(
                        Instant.now(), patientTtlHours))
                .append("lastAccessAt", Instant.now().toString());
        if (phoneVerified) {
            // 只记脱敏号与验证方式，手机号全文不落库。
            binding.append("phoneVerifiedVia", "wechat")
                    .append("maskedPhone", wechatMaskedPhone.trim());
        } else if (smsVerification != null) {
            binding.append("phoneVerifiedVia", "sms")
                    .append("maskedPhone", smsVerification.maskedPhone);
        }
        replaceBinding(visitID, token, binding);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", token);
        out.put("profile", profile(match));
        if (phoneVerified) {
            out.put("phoneVerified", true);
            out.put("maskedPhone", wechatMaskedPhone.trim());
        } else if (smsVerification != null) {
            out.put("smsVerified", true);
            out.put("maskedPhone", smsVerification.maskedPhone);
        }
        return out;
    }

    /**
     * 微信已绑定患者免密登录：按 visitID 复用 bindings 会话机制发新 token。
     * ORDB 只读校验手术记录仍存在；不存在则拒绝（绑定可能已失效）。
     */
    public Map<String, Object> issueSessionForVisit(String visitID) {
        if (visitID == null || visitID.trim().isEmpty()) {
            throw new IllegalArgumentException("微信绑定缺少住院号，请重新绑定");
        }
        String vid = visitID.trim();
        Document match = ordb.findOne(
                new Query(Criteria.where("visitID").is(vid)),
                Document.class, "operation");
        if (match == null) {
            throw new IllegalArgumentException("未找到匹配的住院手术记录，请重新绑定");
        }
        Document patient = match.get("patient", Document.class);
        String token = UUID.randomUUID().toString().replace("-", "");
        Document binding = new Document()
                .append("token", token)
                .append("visitID", vid)
                .append("patientID", match.getString("patientID"))
                .append("name", patient == null ? null : patient.getString("name"))
                .append("createdAt", Instant.now().toString())
                .append("expiresAt", SessionExpiry.expiresAt(
                        Instant.now(), patientTtlHours))
                .append("lastAccessAt", Instant.now().toString())
                .append("via", "wechat");
        replaceBinding(vid, token, binding);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", token);
        out.put("profile", profile(match));
        return out;
    }

    /**
     * 会话单例原子替换：先清同住院号的其它会话（含历史重复），再 replaceOne
     * upsert。原 deleteMany+insertOne 在并发绑定下会留下两个有效 token，
     * 且两步之间无会话；唯一索引 bindings.visitID + duplicate key 重试收敛后
     * 并发绑定只有一个 token 生效（后到者胜，与单会话语义一致）。
     */
    private void replaceBinding(String visitID, String token, Document binding) {
        app.getCollection("bindings").deleteMany(new Document("visitID", visitID)
                .append("token", new Document("$ne", token)));
        MongoWrites.replaceUpsert(app.getCollection("bindings"),
                new Document("visitID", visitID), binding);
    }

    public Document requireBinding(String token) {
        if (token == null || token.trim().isEmpty()) {
            throw new SecurityException("未登录");
        }
        Document b = app.findOne(
                new Query(Criteria.where("token").is(token)),
                Document.class,
                "bindings");
        if (b == null) {
            throw new SecurityException("登录已失效，请重新绑定");
        }
        if (SessionExpiry.isExpired(b, patientTtlHours, Instant.now())) {
            throw new SecurityException("登录已过期，请重新绑定");
        }
        // 轮询接口高频调用：lastAccessAt 最多 5 分钟落一次，避免每次鉴权都写库。
        Instant now = Instant.now();
        if (shouldTouchLastAccess(b.getString("lastAccessAt"), now)) {
            app.getCollection("bindings").updateOne(
                    new Document("token", token),
                    new Document("$set", new Document("lastAccessAt", now.toString())));
            b.put("lastAccessAt", now.toString());
        }
        return b;
    }

    /** lastAccessAt 缺失/不可解析/距今 >=5 分钟才需要刷新。 */
    static boolean shouldTouchLastAccess(String lastAccessAt, Instant now) {
        if (lastAccessAt == null || lastAccessAt.isBlank()) return true;
        try {
            return !Instant.parse(lastAccessAt.trim())
                    .isAfter(now.minusSeconds(5 * 60));
        } catch (Exception e) {
            return true;
        }
    }

    public List<Map<String, Object>> mySurgeries(String token) {
        Document b = requireBinding(token);
        Query q = new Query(Criteria.where("visitID").is(b.getString("visitID")))
                .with(org.springframework.data.domain.Sort.by(
                        org.springframework.data.domain.Sort.Direction.DESC, "createTime"))
                .limit(20);
        List<Document> ops = filterOwned(b,
                ordb.find(q, Document.class, "operation"));
        List<Map<String, Object>> timelines = progress.buildTimelines(ops);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            Document op = ops.get(i);
            Map<String, Object> row = summary(op);
            Map<String, Object> timeline = timelines.get(i);
            row.put("phase", timeline.get("phase"));
            row.put("phaseLabel", timeline.get("phaseLabel"));
            out.add(row);
        }
        return out;
    }

    /**
     * 患者归属判定：visitID 必须一致；binding 与手术记录都有 patientID 时
     * 还必须一致（住院号被他人复用/同住院号多患者时防串号）。
     * 任一侧 patientID 缺失时退回 visitID 判定（存量数据兼容）。
     */
    public static boolean ownsOperation(Document binding, Document op) {
        if (binding == null || op == null) return false;
        String visitID = binding.getString("visitID");
        if (visitID == null || !visitID.equals(op.getString("visitID"))) {
            return false;
        }
        String boundPatient = binding.getString("patientID");
        String opPatient = op.getString("patientID");
        return boundPatient == null || boundPatient.isBlank()
                || opPatient == null || opPatient.isBlank()
                || boundPatient.equals(opPatient);
    }

    /**
     * 自有库患者记录归属判定：查询已按 visitID 圈定，此处再防住院号复用——
     * 记录带 patientID 且与 binding 不一致则不属于当前患者；
     * 旧记录无 patientID 时兼容放行（上线前应清理/回填，见阻断清单）。
     */
    public static boolean ownsRecord(Document binding, Document record) {
        if (binding == null || record == null) return false;
        String recordVisit = record.getString("visitID");
        if (recordVisit != null && !recordVisit.equals(binding.getString("visitID"))) {
            return false;
        }
        String boundPatient = binding.getString("patientID");
        String recordPatient = record.getString("patientID");
        return boundPatient == null || boundPatient.isBlank()
                || recordPatient == null || recordPatient.isBlank()
                || boundPatient.equals(recordPatient);
    }

    /** 自有库记录列表过滤（ownsRecord 口径）。 */
    public static List<Document> filterOwnedRecords(Document binding,
                                                    List<Document> records) {
        List<Document> out = new ArrayList<>();
        if (records != null) {
            for (Document r : records) {
                if (ownsRecord(binding, r)) out.add(r);
            }
        }
        return out;
    }

    /** 列表查询后过滤掉 patientID 不一致的手术（住院号复用防串号）。 */
    public static List<Document> filterOwned(Document binding, List<Document> ops) {
        List<Document> out = new ArrayList<>();
        if (ops != null) {
            for (Document op : ops) {
                if (ownsOperation(binding, op)) out.add(op);
            }
        }
        return out;
    }

    /** 按 operId 取手术并校验归属：不存在 404、无权 403。患者端统一入口。 */
    public Document requireOwnedOperation(Document binding, String operId) {
        Document op = findOperation(operId);
        if (op == null) {
            throw new ApiException(404, "手术记录不存在");
        }
        if (!ownsOperation(binding, op)) {
            throw new ApiException(403, "无权查看该手术");
        }
        return op;
    }

    public Map<String, Object> progressOf(String token, String operId) {
        Document b = requireBinding(token);
        Document op = requireOwnedOperation(b, operId);
        Map<String, Object> out = progress.buildTimeline(op);
        out.put("patient", profile(op));
        return out;
    }

    public Document findOperation(String operId) {
        if (operId == null || operId.trim().isEmpty()) return null;
        String id = operId.trim();
        if (id.matches("[0-9a-fA-F]{24}")) {
            Document byOid = ordb.findOne(
                    new Query(Criteria.where("_id").is(new org.bson.types.ObjectId(id))),
                    Document.class,
                    "operation");
            if (byOid != null) return byOid;
        }
        Document byStr = ordb.findOne(
                new Query(Criteria.where("_id").is(id)),
                Document.class,
                "operation");
        if (byStr != null) return byStr;
        return ordb.findOne(
                new Query(Criteria.where("operId").is(id)),
                Document.class,
                "operation");
    }

    /**
     * 批量版 findOperation：至多 3 次 $in 查询（ObjectId _id / 字符串 _id /
     * operId 字段，逐级只查未命中者），优先级与单查一致。
     * 返回 map 以入参 id（trim 后）为键，未找到的不放入。
     */
    public Map<String, Document> findOperations(Collection<String> operIds) {
        Map<String, Document> out = new HashMap<>();
        if (operIds == null || operIds.isEmpty()) return out;
        List<String> wanted = new ArrayList<>();
        for (String raw : operIds) {
            if (raw == null || raw.trim().isEmpty()) continue;
            String id = raw.trim();
            if (!wanted.contains(id)) wanted.add(id);
        }
        if (wanted.isEmpty()) return out;

        List<org.bson.types.ObjectId> oids = new ArrayList<>();
        Map<String, String> oidToId = new HashMap<>();
        for (String id : wanted) {
            if (id.matches("[0-9a-fA-F]{24}")) {
                org.bson.types.ObjectId oid = new org.bson.types.ObjectId(id);
                oids.add(oid);
                oidToId.put(oid.toHexString(), id);
            }
        }
        if (!oids.isEmpty()) {
            List<Document> docs = ordb.find(
                    new Query(Criteria.where("_id").in(oids)),
                    Document.class, "operation");
            if (docs != null) {
                for (Document d : docs) {
                    String key = oidToId.get(
                            ProgressService.idToString(d.get("_id")));
                    if (key != null) out.putIfAbsent(key, d);
                }
            }
        }
        List<String> missing = new ArrayList<>();
        for (String id : wanted) if (!out.containsKey(id)) missing.add(id);
        if (!missing.isEmpty()) {
            List<Document> docs = ordb.find(
                    new Query(Criteria.where("_id").in(missing)),
                    Document.class, "operation");
            if (docs != null) {
                for (Document d : docs) {
                    String key = ProgressService.idToString(d.get("_id"));
                    if (key != null && missing.contains(key)) {
                        out.putIfAbsent(key, d);
                    }
                }
            }
        }
        missing.removeIf(out::containsKey);
        if (!missing.isEmpty()) {
            List<Document> docs = ordb.find(
                    new Query(Criteria.where("operId").in(missing)),
                    Document.class, "operation");
            if (docs != null) {
                for (Document d : docs) {
                    String key = d.getString("operId");
                    if (key != null && missing.contains(key)) {
                        out.putIfAbsent(key, d);
                    }
                }
            }
        }
        return out;
    }

    /** 分阶段宣教（与知识检索同源）。内容待院方审核，不替代医嘱。 */
    public Map<String, Object> education(String token, String stage) {
        requireBinding(token);
        String wanted = stage == null || stage.isBlank() ? "all" : stage.trim().toLowerCase();
        if (!List.of("preop", "day", "postop", "all").contains(wanted)) {
            throw new IllegalArgumentException("stage 仅支持 preop/day/postop/all");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> item : knowledge.educationItems()) {
            if ("all".equals(wanted) || wanted.equals(item.get("stage"))) items.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("stage", wanted);
        return out;
    }

    public Map<String, Object> messages(String token) {
        Document b = requireBinding(token);
        List<Map<String, Object>> list = new ArrayList<>();
        List<Document> ops = ordb.find(
                new Query(Criteria.where("visitID").is(b.getString("visitID")))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC,
                                "createTime"))
                        .limit(5),
                Document.class,
                "operation");
        ops = filterOwned(b, ops);
        if (!ops.isEmpty()) {
            Map<String, Object> t = progress.buildTimeline(ops.get(0));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.get("operId"));
            m.put("title", "手术进度提醒");
            String content = "当前状态：" + t.get("phaseLabel");
            if (t.get("planTime") != null) {
                // 正文是展示文本：按上海时区格式化，勿直拼 ISO UTC 原文（少 8 小时）
                content = content + "，计划时间 "
                        + ProgressService.displayTime(t.get("planTime"));
            }
            m.put("content", content);
            m.put("time", Instant.now().toString());
            list.add(m);
        } else {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", "welcome");
            m.put("title", "绑定成功");
            m.put("content", "已关联您的住院手术信息，有排班或进度变更将在此提醒。");
            m.put("time", Instant.now().toString());
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        return out;
    }

    public Map<String, Object> profile(Document op) {
        Document p = op.get("patient", Document.class);
        Document a = op.get("appliedInfo", Document.class);
        Map<String, Object> m = new LinkedHashMap<>();
        if (p != null) {
            m.put("name", p.getString("name"));
            m.put("sex", p.getString("sex"));
            m.put("strAge", p.getString("strAge"));
        }
        m.put("visitID", op.getString("visitID"));
        if (a != null) {
            m.put("operName", a.getString("nishiOper"));
            m.put("srcDeptName", a.getString("srcDeptName"));
        }
        return m;
    }

    private Map<String, Object> summary(Document op) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("operId", ProgressService.idToString(op.get("_id")));
        m.putAll(profile(op));
        Document schedule = op.get("schedule", Document.class);
        if (schedule != null) {
            m.put("planTime", schedule.get("planTime"));
            m.put("operRoom", schedule.getString("operRoom"));
            m.put("operIndex", schedule.getString("operIndex"));
            m.put("scheduleFlag", schedule.getString("flag"));
        }
        Document applied = op.get("appliedInfo", Document.class);
        if (applied != null) {
            m.put("urgent", "urgent".equals(applied.getString("type")));
        }
        return m;
    }
}
