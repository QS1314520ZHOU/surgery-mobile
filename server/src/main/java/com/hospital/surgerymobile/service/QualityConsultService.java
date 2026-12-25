package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.security.StaffIdentity;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 剩余清单扩展：质控整改闭环（问题 → 整改 → 复核关闭/重开）与
 * 医护咨询留言（患者留言 → 医护回复，非急诊通道）。
 * 写入只进自有库 quality_issues / consult_messages / audit_logs；ORDB 只读校验归属。
 * 审计不记正文（整改说明/留言/回复内容均不进审计）。
 */
@Service
public class QualityConsultService {

    static final String CONSULT_DISCLAIMER =
            "咨询留言为非急诊通道，医护回复时间不确定；如有紧急不适请立即联系病区医护或拨打急救电话。";

    private final MongoTemplate app;
    private final PatientService patientService;
    private final StaffService staffService;
    private final WechatService wechat;

    @Autowired
    public QualityConsultService(@Qualifier("appTemplate") MongoTemplate appTemplate, PatientService patientService,
                                 StaffService staffService, WechatService wechat) {
        this.app = appTemplate;
        this.patientService = patientService;
        this.staffService = staffService;
        this.wechat = wechat;
    }

    /** 单测/旧构造兼容：不触发微信订阅消息。 */
    public QualityConsultService(@Qualifier("appTemplate") MongoTemplate appTemplate, PatientService patientService,
                                 StaffService staffService) {
        this(appTemplate, patientService, staffService, null);
    }

    // ---------- 质控整改 ----------

    /** 创建质控问题：status=open，责任人/标题必填，dueDate 可选 yyyy-MM-dd。 */
    public Map<String, Object> createQualityIssue(String token, Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        if (body == null) throw new IllegalArgumentException("缺少质控问题内容");
        String title = requiredText(body.get("title"), "问题标题", 200);
        String assignee = requiredText(body.get("assignee"), "整改责任人", 50);
        String metricKey = optionalText(body.get("metricKey"), "metricKey", 64);
        String detail = optionalText(body.get("detail"), "问题说明", 1000);
        String dueDate = validateDueDate(body.get("dueDate"));
        String idemKey = MongoWrites.idempotencyKey(body);
        String id = idemKey == null ? UUID.randomUUID().toString()
                : MongoWrites.deterministicId("quality_issue",
                        session.getString("staffId"), idemKey);
        String now = Instant.now().toString();
        Document doc = new Document()
                .append("_id", id)
                .append("id", id)
                .append("title", title)
                .append("metricKey", metricKey)
                .append("detail", detail)
                .append("assignee", assignee)
                .append("status", "open")
                .append("createdBy", session.getString("trueName"))
                .append("createdByStaffId", session.getString("staffId"))
                .append("createdAt", now)
                .append("dueDate", dueDate)
                .append("rectifyNote", null)
                .append("rectifiedBy", null)
                .append("rectifiedAt", null)
                .append("reviewStatus", null)
                .append("reviewedBy", null)
                .append("reviewedAt", null)
                .append("reviewComment", null);
        if (idemKey != null) doc.append("idempotencyKey", idemKey);
        if (!MongoWrites.insertIdempotent(
                app.getCollection("quality_issues"), doc)) {
            Document existing = app.findOne(
                    new Query(Criteria.where("_id").is(id)),
                    Document.class, "quality_issues");
            Map<String, Object> dup = qualityView(existing == null ? doc : existing);
            dup.put("ok", true);
            dup.put("duplicated", true);
            return dup;
        }
        audit("quality_issue_create", id, null, session, "open");
        Map<String, Object> out = qualityView(doc);
        out.put("ok", true);
        out.put("duplicated", false);
        return out;
    }

    /** 质控问题列表：status=all|open|rectified|closed，openCount 为待整改全量口径。 */
    public Map<String, Object> qualityIssues(String token, String status) {
        staffService.requireStaff(token);
        String wanted = status == null || status.isBlank()
                ? "all" : status.trim().toLowerCase();
        if (!List.of("all", "open", "rectified", "closed").contains(wanted)) {
            throw new IllegalArgumentException("status 仅支持 all/open/rectified/closed");
        }
        Query query = "all".equals(wanted)
                ? new Query() : new Query(Criteria.where("status").is(wanted));
        List<Document> docs = app.find(query
                        .with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(100),
                Document.class, "quality_issues");
        List<Map<String, Object>> list = new ArrayList<>();
        if (docs != null) for (Document d : docs) list.add(qualityView(d));
        long openCount = app.count(new Query(Criteria.where("status").is("open")),
                "quality_issues");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("openCount", openCount);
        return out;
    }

    /** 提交整改：open/rectified → rectified（已关闭不可整改），note 必填。 */
    public Map<String, Object> rectifyQualityIssue(String token, String id,
                                                   Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        Document doc = requireQualityIssue(id);
        String note = requiredText(body == null ? null : body.get("note"), "整改说明", 1000);
        String status = doc.getString("status");
        if ("closed".equals(status)) {
            throw new IllegalArgumentException("已关闭的质控问题不可再整改");
        }
        if (!"open".equals(status) && !"rectified".equals(status)) {
            throw new IllegalArgumentException("当前状态不可整改：" + status);
        }
        // 同一整改说明重复提交幂等返回，不覆盖时间、不重复审计，
        // 也不清掉并发复核结果。
        if ("rectified".equals(status) && note.equals(doc.getString("rectifyNote"))
                && java.util.Objects.equals(session.getString("trueName"),
                        doc.getString("rectifiedBy"))) {
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("ok", true);
            dup.put("id", doc.getString("id"));
            dup.put("status", "rectified");
            dup.put("rectifiedBy", doc.getString("rectifiedBy"));
            dup.put("rectifiedAt", doc.getString("rectifiedAt"));
            dup.put("duplicated", true);
            return dup;
        }
        String now = Instant.now().toString();
        // CAS：状态/整改时间与读到的一致才生效。并发复核关闭后整改不能
        // 把已关闭问题打回 rectified；并发两份整改只有一份生效。
        long modified = MongoWrites.modified(app.getCollection("quality_issues")
                .updateOne(new Document("id", doc.getString("id"))
                                .append("status", status)
                                .append("rectifiedAt", doc.getString("rectifiedAt")),
                        new Document("$set", new Document()
                                .append("status", "rectified")
                                .append("rectifyNote", note)
                                .append("rectifiedBy", session.getString("trueName"))
                                .append("rectifiedByStaffId",
                                        session.getString("staffId"))
                                .append("rectifiedAt", now)
                                .append("reviewStatus", null)
                                .append("reviewedBy", null)
                                .append("reviewedAt", null)
                                .append("reviewComment", null))));
        if (modified == 0) {
            throw new IllegalArgumentException("质控问题状态已变化，请刷新后重试");
        }
        audit("quality_issue_rectify", doc.getString("id"), null, session, "rectified");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("id", doc.getString("id"));
        out.put("status", "rectified");
        out.put("rectifiedBy", session.getString("trueName"));
        out.put("rectifiedAt", now);
        return out;
    }

    /** 复核：仅 rectified 可复核；closed 关闭，reopen 回 open 重新整改。 */
    public Map<String, Object> reviewQualityIssue(String token, String id,
                                                  Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        Document doc = requireQualityIssue(id);
        String result = body == null ? null : str(body.get("result"));
        if (!"closed".equals(result) && !"reopen".equals(result)) {
            throw new IllegalArgumentException("result 仅支持 closed/reopen");
        }
        String comment = optionalText(body.get("comment"), "复核意见", 500);
        String nextStatus = "closed".equals(result) ? "closed" : "open";
        // 同一复核结果重复提交（超时重试）幂等返回原结果，不再报错/重复审计。
        if (nextStatus.equals(doc.getString("status"))
                && result.equals(doc.getString("reviewStatus"))) {
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("ok", true);
            dup.put("id", doc.getString("id"));
            dup.put("status", nextStatus);
            dup.put("reviewStatus", result);
            dup.put("reviewedBy", doc.getString("reviewedBy"));
            dup.put("reviewedAt", doc.getString("reviewedAt"));
            dup.put("duplicated", true);
            return dup;
        }
        if (!"rectified".equals(doc.getString("status"))) {
            throw new IllegalArgumentException("仅待复核（已整改）问题可复核，当前状态："
                    + doc.getString("status"));
        }
        // 四眼原则：整改人不得复核自己的整改。
        if (StaffIdentity.samePerson(session.getString("staffId"),
                session.getString("trueName"),
                doc.getString("rectifiedByStaffId"),
                doc.getString("rectifiedBy"))) {
            throw new ApiException(403, "整改人不能复核自己的整改");
        }
        String now = Instant.now().toString();
        // CAS：只有仍处于 rectified 才复核，并发复核/整改只有一方生效。
        long modified = MongoWrites.modified(app.getCollection("quality_issues")
                .updateOne(new Document("id", doc.getString("id"))
                                .append("status", "rectified")
                                .append("rectifiedAt", doc.getString("rectifiedAt")),
                        new Document("$set", new Document()
                                .append("status", nextStatus)
                                .append("reviewStatus", result)
                                .append("reviewedBy", session.getString("trueName"))
                                .append("reviewedAt", now)
                                .append("reviewComment", comment))));
        if (modified == 0) {
            throw new IllegalArgumentException("质控问题状态已变化，请刷新后重试");
        }
        audit("quality_issue_review", doc.getString("id"), null, session, nextStatus);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("id", doc.getString("id"));
        out.put("status", nextStatus);
        out.put("reviewStatus", result);
        out.put("reviewedBy", session.getString("trueName"));
        out.put("reviewedAt", now);
        return out;
    }

    private Document requireQualityIssue(String id) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("缺少质控问题 id");
        Document doc = app.findOne(new Query(Criteria.where("id").is(id.trim())),
                Document.class, "quality_issues");
        if (doc == null) throw new ApiException(404, "质控问题不存在");
        return doc;
    }

    static Map<String, Object> qualityView(Document d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getString("id") != null ? d.getString("id") : String.valueOf(d.get("_id")));
        m.put("title", d.getString("title"));
        m.put("metricKey", d.getString("metricKey"));
        m.put("detail", d.getString("detail"));
        m.put("assignee", d.getString("assignee"));
        m.put("status", d.getString("status"));
        m.put("createdBy", d.getString("createdBy"));
        m.put("createdAt", d.getString("createdAt"));
        m.put("dueDate", d.getString("dueDate"));
        m.put("rectifyNote", d.getString("rectifyNote"));
        m.put("rectifiedBy", d.getString("rectifiedBy"));
        m.put("rectifiedAt", d.getString("rectifiedAt"));
        m.put("reviewStatus", d.getString("reviewStatus"));
        m.put("reviewedBy", d.getString("reviewedBy"));
        m.put("reviewedAt", d.getString("reviewedAt"));
        m.put("reviewComment", d.getString("reviewComment"));
        return m;
    }

    static String validateDueDate(Object raw) {
        String value = raw == null ? null : String.valueOf(raw).trim();
        if (value == null || value.isEmpty()) return null;
        try {
            return LocalDate.parse(value).toString();
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("dueDate 须为 yyyy-MM-dd");
        }
    }

    // ---------- 咨询留言 ----------

    /** 患者留言：content 必填，operId 可选（给了必须属于本人）；非急诊通道。 */
    public Map<String, Object> createConsultMessage(String token, Map<String, Object> body) {
        Document binding = patientService.requireBinding(token);
        if (body == null) throw new IllegalArgumentException("缺少留言内容");
        String content = requiredText(body.get("content"), "留言内容", 1000);
        String operId = optionalText(body.get("operId"), "operId", 64);
        String canonicalOperId = null;
        if (operId != null) {
            Document op = patientService.findOperation(operId);
            if (op == null) throw new ApiException(404, "手术记录不存在");
            if (!PatientService.ownsOperation(binding, op)) {
                throw new ApiException(403, "无权关联该手术");
            }
            canonicalOperId = ProgressService.idToString(op.get("_id"));
        }
        String idemKey = MongoWrites.idempotencyKey(body);
        String id = idemKey == null ? UUID.randomUUID().toString()
                : MongoWrites.deterministicId("consult_message",
                        binding.getString("visitID"), idemKey);
        String now = Instant.now().toString();
        Document doc = new Document()
                .append("_id", id)
                .append("id", id)
                .append("visitID", binding.getString("visitID"))
                .append("patientID", binding.getString("patientID"))
                .append("patientNameMasked", maskName(binding.getString("name")))
                .append("operId", canonicalOperId)
                .append("content", content)
                .append("status", "pending")
                .append("transferStatus", "none")
                .append("transferNote", null)
                .append("transferredBy", null)
                .append("transferredAt", null)
                .append("createdAt", now)
                .append("reply", null)
                .append("repliedBy", null)
                .append("repliedAt", null);
        if (idemKey != null) doc.append("idempotencyKey", idemKey);
        if (!MongoWrites.insertIdempotent(
                app.getCollection("consult_messages"), doc)) {
            Document existing = app.findOne(
                    new Query(Criteria.where("_id").is(id)),
                    Document.class, "consult_messages");
            Map<String, Object> dup = consultView(
                    existing == null ? doc : existing, false);
            dup.put("ok", true);
            dup.put("duplicated", true);
            return dup;
        }
        audit("consult_message_create", id, binding.getString("visitID"), null, "pending");
        Map<String, Object> out = consultView(doc, false);
        out.put("ok", true);
        out.put("duplicated", false);
        return out;
    }

    /** 患者查看本人留言与回复（倒序，上限 50）。 */
    public Map<String, Object> myConsultMessages(String token) {
        Document binding = patientService.requireBinding(token);
        List<Document> docs = app.find(new Query(Criteria.where("visitID")
                        .is(binding.getString("visitID")))
                        .with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(50),
                Document.class, "consult_messages");
        List<Map<String, Object>> list = new ArrayList<>();
        if (docs != null) for (Document d : docs) {
            if (PatientService.ownsRecord(binding, d)) {
                list.add(consultView(d, false));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("disclaimer", CONSULT_DISCLAIMER);
        return out;
    }

    /**
     * 医护留言列表：status=all|pending|replied|transferred|resolved。
     * pending 为待回复且未转人工办结（transferStatus != resolved，与待办口径一致）；
     * transferred/resolved 按 transferStatus 筛选。患者姓名脱敏展示。
     */
    public Map<String, Object> staffConsultMessages(String token, String status) {
        staffService.requireStaff(token);
        String wanted = status == null || status.isBlank()
                ? "all" : status.trim().toLowerCase();
        if (!List.of("all", "pending", "replied", "transferred", "resolved")
                .contains(wanted)) {
            throw new IllegalArgumentException(
                    "status 仅支持 all/pending/replied/transferred/resolved");
        }
        Query query;
        switch (wanted) {
            case "pending":
                query = new Query(new Criteria().andOperator(
                        Criteria.where("status").is("pending"),
                        Criteria.where("transferStatus").ne("resolved")));
                break;
            case "transferred":
            case "resolved":
                query = new Query(Criteria.where("transferStatus").is(wanted));
                break;
            case "replied":
                query = new Query(Criteria.where("status").is("replied"));
                break;
            default:
                query = new Query();
        }
        List<Document> docs = app.find(query
                        .with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(100),
                Document.class, "consult_messages");
        List<Map<String, Object>> list = new ArrayList<>();
        if (docs != null) for (Document d : docs) list.add(consultView(d, true));
        long pendingCount = app.count(new Query(new Criteria().andOperator(
                        Criteria.where("status").is("pending"),
                        Criteria.where("transferStatus").ne("resolved"))),
                "consult_messages");
        long transferredCount = app.count(
                new Query(Criteria.where("transferStatus").is("transferred")),
                "consult_messages");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("pendingCount", pendingCount);
        out.put("transferredCount", transferredCount);
        out.put("disclaimer", CONSULT_DISCLAIMER);
        return out;
    }

    /** 医护按 id 取单条咨询留言（回复草稿等场景）：不存在 404，姓名脱敏。 */
    public Map<String, Object> staffConsultMessage(String token, String id) {
        staffService.requireStaff(token);
        return consultView(requireConsult(id), true);
    }

    /**
     * S08 转人工：超出咨询服务范围时标记 transferred，记录说明/操作人/时间；
     * 仅待回复留言可转，已转人工重复调用幂等返回原记录；审计不记 note 正文。
     */
    public Map<String, Object> transferConsultMessage(String token, String id,
                                                      Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        Document doc = requireConsult(id);
        String current = transferStatusOf(doc);
        if ("transferred".equals(current)) {
            return transferOut(doc);
        }
        if ("resolved".equals(current)) {
            throw new IllegalArgumentException("该留言转人工已办结，不能再次转人工");
        }
        if (!"pending".equals(doc.getString("status"))) {
            throw new IllegalArgumentException("已回复留言不能转人工");
        }
        String note = optionalText(body == null ? null : body.get("note"),
                "转人工说明", 500);
        String now = Instant.now().toString();
        // CAS：仍为待回复且未转人工才生效；并发转人工/回复输家回读赢家结果。
        long modified = MongoWrites.modified(app.getCollection("consult_messages")
                .updateOne(new Document("id", doc.getString("id"))
                                .append("status", "pending")
                                .append("transferStatus", doc.getString("transferStatus")),
                        new Document("$set", new Document()
                                .append("transferStatus", "transferred")
                                .append("transferNote", note)
                                .append("transferredBy", session.getString("trueName"))
                                .append("transferredAt", now))));
        if (modified == 0) {
            Document again = requireConsult(id);
            if ("transferred".equals(transferStatusOf(again))
                    || "resolved".equals(transferStatusOf(again))) {
                return transferOut(again);
            }
            throw new IllegalArgumentException("留言状态已变化，请刷新后重试");
        }
        audit("consult_message_transfer", doc.getString("id"),
                doc.getString("visitID"), session, "transferred");
        doc.append("transferStatus", "transferred")
                .append("transferNote", note)
                .append("transferredBy", session.getString("trueName"))
                .append("transferredAt", now);
        return transferOut(doc);
    }

    /** S08 转人工办结：仅 transferred 可办结，重复调用幂等；办结后不再计入待回复待办。 */
    public Map<String, Object> resolveConsultTransfer(String token, String id,
                                                      Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        Document doc = requireConsult(id);
        String current = transferStatusOf(doc);
        if ("resolved".equals(current)) {
            return transferOut(doc);
        }
        if (!"transferred".equals(current)) {
            throw new IllegalArgumentException("该留言未转人工，不能办结");
        }
        String note = optionalText(body == null ? null : body.get("note"),
                "办结说明", 500);
        String now = Instant.now().toString();
        Document set = new Document()
                .append("transferStatus", "resolved")
                .append("transferResolvedBy", session.getString("trueName"))
                .append("transferResolvedAt", now);
        if (note != null) set.append("transferResolveNote", note);
        long modified = MongoWrites.modified(app.getCollection("consult_messages")
                .updateOne(new Document("id", doc.getString("id"))
                                .append("transferStatus", "transferred"),
                        new Document("$set", set)));
        if (modified == 0) {
            Document again = requireConsult(id);
            if ("resolved".equals(transferStatusOf(again))) {
                return transferOut(again);
            }
            throw new IllegalArgumentException("留言状态已变化，请刷新后重试");
        }
        audit("consult_message_transfer_resolve", doc.getString("id"),
                doc.getString("visitID"), session, "resolved");
        doc.append("transferStatus", "resolved")
                .append("transferResolvedBy", session.getString("trueName"))
                .append("transferResolvedAt", now);
        if (note != null) doc.append("transferResolveNote", note);
        return transferOut(doc);
    }

    private Document requireConsult(String id) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("缺少留言 id");
        Document doc = app.findOne(new Query(Criteria.where("id").is(id.trim())),
                Document.class, "consult_messages");
        if (doc == null) throw new ApiException(404, "咨询留言不存在");
        return doc;
    }

    static String transferStatusOf(Document d) {
        String s = d.getString("transferStatus");
        return s == null || s.isBlank() ? "none" : s;
    }

    private Map<String, Object> transferOut(Document doc) {
        Map<String, Object> out = consultView(doc, true);
        out.put("ok", true);
        return out;
    }

    /** 医护回复留言：reply 必填，状态置 replied（可更新回复），审计不记正文。 */
    public Map<String, Object> replyConsultMessage(String token, String id,
                                                   Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        if (id == null || id.isBlank()) throw new IllegalArgumentException("缺少留言 id");
        String reply = requiredText(body == null ? null : body.get("reply"), "回复内容", 1000);
        Document doc = app.findOne(new Query(Criteria.where("id").is(id.trim())),
                Document.class, "consult_messages");
        if (doc == null) throw new ApiException(404, "咨询留言不存在");
        // 同一回复重复提交幂等返回：不覆盖回复时间、不重复审计/订阅推送。
        if ("replied".equals(doc.getString("status"))
                && reply.equals(doc.getString("reply"))) {
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("ok", true);
            dup.put("id", doc.getString("id"));
            dup.put("status", "replied");
            dup.put("repliedBy", doc.getString("repliedBy"));
            dup.put("repliedAt", doc.getString("repliedAt"));
            dup.put("duplicated", true);
            dup.put("disclaimer", CONSULT_DISCLAIMER);
            return dup;
        }
        String now = Instant.now().toString();
        // CAS：以读到的 repliedAt 为版本，并发两份不同回复只有一份生效，
        // 避免后写覆盖先写且两边都推送。
        long modified = MongoWrites.modified(app.getCollection("consult_messages")
                .updateOne(new Document("id", doc.getString("id"))
                                .append("repliedAt", doc.getString("repliedAt")),
                        new Document("$set", new Document()
                                .append("reply", reply)
                                .append("repliedBy", session.getString("trueName"))
                                .append("repliedAt", now)
                                .append("status", "replied"))));
        if (modified == 0) {
            throw new IllegalArgumentException("留言回复状态已变化，请刷新后重试");
        }
        audit("consult_message_reply", doc.getString("id"),
                doc.getString("visitID"), session, "replied");
        // 订阅消息提醒：配置齐全才发，失败只记 wechat_send_logs，不影响回复主流程。
        if (wechat != null) {
            try {
                wechat.notifyConsultReply(doc.getString("visitID"));
            } catch (Exception ignored) {
                // 发送异常已在 WechatService 内记录/返回，此处兜底不打断回复。
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("id", doc.getString("id"));
        out.put("status", "replied");
        out.put("repliedBy", session.getString("trueName"));
        out.put("repliedAt", now);
        out.put("disclaimer", CONSULT_DISCLAIMER);
        return out;
    }

    static Map<String, Object> consultView(Document d, boolean forStaff) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getString("id") != null ? d.getString("id") : String.valueOf(d.get("_id")));
        if (forStaff) {
            m.put("patientNameMasked", d.getString("patientNameMasked") != null
                    ? d.getString("patientNameMasked") : "—");
        }
        m.put("operId", d.getString("operId"));
        m.put("content", d.getString("content"));
        m.put("status", d.getString("status"));
        m.put("createdAt", d.getString("createdAt"));
        m.put("reply", d.getString("reply"));
        m.put("repliedBy", d.getString("repliedBy"));
        m.put("repliedAt", d.getString("repliedAt"));
        m.put("transferStatus", transferStatusOf(d));
        m.put("transferNote", d.getString("transferNote"));
        m.put("transferredBy", d.getString("transferredBy"));
        m.put("transferredAt", d.getString("transferredAt"));
        m.put("transferResolvedBy", d.getString("transferResolvedBy"));
        m.put("transferResolvedAt", d.getString("transferResolvedAt"));
        m.put("transferResolveNote", d.getString("transferResolveNote"));
        m.put("disclaimer", CONSULT_DISCLAIMER);
        return m;
    }

    static String maskName(String name) {
        if (name == null || name.isBlank()) return "—";
        String n = name.trim();
        if (n.length() == 1) return n + "*";
        if (n.length() == 2) return n.charAt(0) + "*";
        return n.charAt(0) + "**" + n.charAt(n.length() - 1);
    }

    // ---------- 通用 ----------

    static String requiredText(Object raw, String label, int max) {
        String value = raw == null ? null : String.valueOf(raw).trim();
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        if (value.length() > max) {
            throw new IllegalArgumentException(label + "不能超过 " + max + " 字");
        }
        return value;
    }

    static String optionalText(Object raw, String label, int max) {
        if (raw == null) return null;
        String value = String.valueOf(raw).trim();
        if (value.isEmpty()) return null;
        if (value.length() > max) {
            throw new IllegalArgumentException(label + "不能超过 " + max + " 字");
        }
        return value;
    }

    private void audit(String action, String refId, String visitID,
                       Document session, String status) {
        Document doc = new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("action", action)
                .append("refId", refId)
                .append("createdAt", Instant.now().toString());
        if (visitID != null) doc.append("visitID", visitID);
        if (session != null) {
            doc.append("staffId", session.getString("staffId"));
            doc.append("staffName", session.getString("trueName"));
        }
        if (status != null) doc.append("status", status);
        app.getCollection("audit_logs").insertOne(doc);
    }

    private String str(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }
}
