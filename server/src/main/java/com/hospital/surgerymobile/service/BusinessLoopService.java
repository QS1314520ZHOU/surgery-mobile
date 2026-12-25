package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.hospital.surgerymobile.model.ApiException;

import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 业务闭环扩展：术前问卷（患者自报 + 医护审核）、康复日记（患者自报）、
 * 准备事项发布（医护发布 → 患者确认 → 医护查看）。
 * 写入只进自有库 surgery_mobile；ORDB 只读校验手术归属；不生成医疗结论。
 */
@Service
public class BusinessLoopService {

    /** 术前问卷字段与长度上限（患者自报，医护审核）。 */
    static final Map<String, Integer> QUESTIONNAIRE_FIELDS = new LinkedHashMap<>();
    static {
        QUESTIONNAIRE_FIELDS.put("allergy", 500);
        QUESTIONNAIRE_FIELDS.put("medication", 500);
        QUESTIONNAIRE_FIELDS.put("fasting", 200);
        QUESTIONNAIRE_FIELDS.put("smoking", 200);
        QUESTIONNAIRE_FIELDS.put("chronic", 500);
        QUESTIONNAIRE_FIELDS.put("note", 1000);
    }

    private final MongoTemplate app;
    private final PatientService patientService;
    private final StaffService staffService;

    public BusinessLoopService(@Qualifier("appTemplate") MongoTemplate appTemplate, PatientService patientService,
                               StaffService staffService) {
        this.app = appTemplate;
        this.patientService = patientService;
        this.staffService = staffService;
    }

    // ---------- 术前问卷 ----------

    /** 提交术前问卷：归属校验 + 字段长度校验，审核状态置 pending。 */
    public Map<String, Object> submitQuestionnaire(String token, Map<String, Object> body) {
        Document binding = patientService.requireBinding(token);
        if (body == null) throw new IllegalArgumentException("缺少问卷内容");
        String operId = str(body.get("operId"));
        Document op = requireOwnedOperation(binding, operId);
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        Document answers = validateAnswers(body.get("answers"));
        // idempotencyKey：重复提交/重试只落一条，不重复审计（见 MongoWrites）。
        String idemKey = MongoWrites.idempotencyKey(body);
        String docId = idemKey == null ? UUID.randomUUID().toString()
                : MongoWrites.deterministicId("preop_questionnaire",
                        binding.getString("visitID") + "/" + canonicalOperId, idemKey);
        String now = Instant.now().toString();
        Document doc = new Document()
                .append("_id", docId)
                .append("visitID", binding.getString("visitID"))
                .append("patientID", binding.getString("patientID"))
                .append("operId", canonicalOperId)
                .append("answers", answers)
                .append("submittedAt", now)
                .append("reviewStatus", "pending");
        if (idemKey != null) doc.append("idempotencyKey", idemKey);
        if (!MongoWrites.insertIdempotent(
                app.getCollection("preop_questionnaires"), doc)) {
            Document existing = app.findOne(
                    new Query(Criteria.where("_id").is(docId)),
                    Document.class, "preop_questionnaires");
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("ok", true);
            dup.put("operId", canonicalOperId);
            dup.put("submittedAt", existing == null ? now
                    : existing.getString("submittedAt"));
            dup.put("reviewStatus", existing == null ? "pending"
                    : existing.getString("reviewStatus"));
            dup.put("duplicated", true);
            dup.put("note", "问卷为患者自报信息，已提交医护审核，不构成医疗结论");
            return dup;
        }
        audit("preop_questionnaire_submit", canonicalOperId,
                binding.getString("visitID"), null, null, "pending");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("operId", canonicalOperId);
        out.put("submittedAt", now);
        out.put("reviewStatus", "pending");
        out.put("duplicated", false);
        out.put("note", "问卷为患者自报信息，已提交医护审核，不构成医疗结论");
        return out;
    }

    /** 患者查看本人最新问卷与审核状态。 */
    public Map<String, Object> myQuestionnaire(String token, String operId) {
        Document binding = patientService.requireBinding(token);
        Document op = requireOwnedOperation(binding, operId);
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        return questionnaireView(canonicalOperId, latestQuestionnaire(canonicalOperId));
    }

    /** 医护查看某台手术最新术前问卷与审核状态。 */
    public Map<String, Object> staffQuestionnaire(String token, String operId) {
        staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        return questionnaireView(canonicalOperId, latestQuestionnaire(canonicalOperId));
    }

    /** 医护审核问卷：reviewed / need_more，审计不记 comment 正文。 */
    public Map<String, Object> reviewQuestionnaire(String token, String operId,
                                                   Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        String status = body == null ? null : str(body.get("status"));
        if (!"reviewed".equals(status) && !"need_more".equals(status)) {
            throw new IllegalArgumentException("status 仅支持 reviewed/need_more");
        }
        String comment = body == null ? null : str(body.get("comment"));
        if (comment != null && comment.length() > 500) {
            throw new IllegalArgumentException("审核意见不能超过 500 字");
        }
        Document latest = latestQuestionnaire(canonicalOperId);
        if (latest == null) {
            throw new IllegalArgumentException("患者尚未提交术前问卷");
        }
        // 同一审核结果重复提交（重试/双击）幂等返回，不覆盖审核时间、不重复审计。
        if (status.equals(latest.getString("reviewStatus"))
                && java.util.Objects.equals(comment, latest.getString("comment"))
                && java.util.Objects.equals(session.getString("trueName"),
                        latest.getString("reviewedBy"))) {
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("ok", true);
            dup.put("operId", canonicalOperId);
            dup.put("reviewStatus", status);
            dup.put("reviewedBy", latest.getString("reviewedBy"));
            dup.put("reviewedAt", latest.getString("reviewedAt"));
            dup.put("duplicated", true);
            return dup;
        }
        String now = Instant.now().toString();
        // CAS：以读到的 reviewStatus 为条件，两名医护并发审核只有一方生效，
        // 患者并发重提新问卷也不会把审核落到未看过的新答卷上（按 _id 锁定）。
        long modified = MongoWrites.modified(app.getCollection("preop_questionnaires")
                .updateOne(new Document("_id", latest.get("_id"))
                                .append("reviewStatus",
                                        latest.getString("reviewStatus")),
                        new Document("$set", new Document()
                                .append("reviewStatus", status)
                                .append("reviewedBy", session.getString("trueName"))
                                .append("reviewedAt", now)
                                .append("comment", comment))));
        if (modified == 0) {
            throw new IllegalArgumentException("问卷审核状态已变化，请刷新后重试");
        }
        audit("preop_questionnaire_review", canonicalOperId, null,
                session.getString("staffId"), session.getString("trueName"), status);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("operId", canonicalOperId);
        out.put("reviewStatus", status);
        out.put("reviewedBy", session.getString("trueName"));
        out.put("reviewedAt", now);
        return out;
    }

    private Document validateAnswers(Object raw) {
        if (!(raw instanceof Map)) {
            throw new IllegalArgumentException("缺少 answers");
        }
        Map<?, ?> answers = (Map<?, ?>) raw;
        Document out = new Document();
        for (Map.Entry<String, Integer> field : QUESTIONNAIRE_FIELDS.entrySet()) {
            Object value = answers.get(field.getKey());
            if (value == null) continue;
            if (value instanceof Map || value instanceof List) {
                throw new IllegalArgumentException(field.getKey() + " 格式不正确");
            }
            String text = String.valueOf(value).trim();
            if (text.length() > field.getValue()) {
                throw new IllegalArgumentException(
                        field.getKey() + " 不能超过 " + field.getValue() + " 字");
            }
            if (!text.isEmpty()) out.append(field.getKey(), text);
        }
        return out;
    }

    private Document latestQuestionnaire(String operId) {
        List<Document> docs = app.find(new Query(Criteria.where("operId").is(operId))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "submittedAt"))
                        .limit(1),
                Document.class, "preop_questionnaires");
        return docs == null || docs.isEmpty() ? null : docs.get(0);
    }

    private Map<String, Object> questionnaireView(String operId, Document doc) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operId", operId);
        out.put("submitted", doc != null);
        if (doc == null) {
            out.put("answers", null);
            out.put("submittedAt", null);
            out.put("reviewStatus", null);
            out.put("reviewedBy", null);
            out.put("reviewedAt", null);
            out.put("comment", null);
        } else {
            Document answers = doc.get("answers", Document.class);
            out.put("answers", answers == null ? new LinkedHashMap<>() : new LinkedHashMap<>(answers));
            out.put("submittedAt", doc.getString("submittedAt"));
            out.put("reviewStatus", doc.getString("reviewStatus") != null
                    ? doc.getString("reviewStatus") : "pending");
            out.put("reviewedBy", doc.getString("reviewedBy"));
            out.put("reviewedAt", doc.getString("reviewedAt"));
            out.put("comment", doc.getString("comment"));
        }
        out.put("note", "问卷为患者自报信息，由医护审核，不构成医疗结论");
        return out;
    }

    // ---------- 康复日记 ----------

    /** 记录康复日记（患者自报）：归属校验，pain 0-10。 */
    public Map<String, Object> addRehabDiary(String token, Map<String, Object> body) {
        Document binding = patientService.requireBinding(token);
        if (body == null) throw new IllegalArgumentException("缺少日记内容");
        Document op = requireOwnedOperation(binding, str(body.get("operId")));
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        Object pain = validatePain(body.get("pain"));
        String activity = str(body.get("activity"));
        String note = str(body.get("note"));
        if (activity != null && activity.length() > 200) {
            throw new IllegalArgumentException("activity 不能超过 200 字");
        }
        if (note != null && note.length() > 1000) {
            throw new IllegalArgumentException("note 不能超过 1000 字");
        }
        if (pain == null && activity == null && note == null) {
            throw new IllegalArgumentException("请至少填写疼痛、活动或备注一项");
        }
        String idemKey = MongoWrites.idempotencyKey(body);
        String docId = idemKey == null ? UUID.randomUUID().toString()
                : MongoWrites.deterministicId("rehab_diary",
                        binding.getString("visitID") + "/" + canonicalOperId, idemKey);
        String now = Instant.now().toString();
        Document doc = new Document()
                .append("_id", docId)
                .append("visitID", binding.getString("visitID"))
                .append("patientID", binding.getString("patientID"))
                .append("operId", canonicalOperId)
                .append("pain", pain)
                .append("activity", activity)
                .append("note", note)
                .append("createdAt", now);
        if (idemKey != null) doc.append("idempotencyKey", idemKey);
        if (!MongoWrites.insertIdempotent(app.getCollection("rehab_diary"), doc)) {
            Document existing = app.findOne(
                    new Query(Criteria.where("_id").is(docId)),
                    Document.class, "rehab_diary");
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("ok", true);
            dup.put("id", docId);
            dup.put("operId", canonicalOperId);
            dup.put("createdAt", existing == null ? now
                    : existing.getString("createdAt"));
            dup.put("duplicated", true);
            dup.put("note", "康复日记为患者自报记录，供随访参考");
            return dup;
        }
        audit("rehab_diary_create", canonicalOperId,
                binding.getString("visitID"), null, null, null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("id", doc.getString("_id"));
        out.put("operId", canonicalOperId);
        out.put("createdAt", now);
        out.put("duplicated", false);
        out.put("note", "康复日记为患者自报记录，供随访参考");
        return out;
    }

    /** 本人康复日记列表（倒序，上限 100）。 */
    public Map<String, Object> rehabDiary(String token, String operId) {
        Document binding = patientService.requireBinding(token);
        Document op = requireOwnedOperation(binding, operId);
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        List<Document> docs = app.find(new Query(Criteria.where("visitID")
                        .is(binding.getString("visitID"))
                        .and("operId").is(canonicalOperId))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "createdAt"))
                        .limit(100),
                Document.class, "rehab_diary");
        List<Map<String, Object>> list = new ArrayList<>();
        if (docs != null) {
            for (Document d : docs) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", d.getString("_id"));
                m.put("operId", d.getString("operId"));
                m.put("pain", d.get("pain"));
                m.put("activity", d.getString("activity"));
                m.put("note", d.getString("note"));
                m.put("createdAt", d.getString("createdAt"));
                list.add(m);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operId", canonicalOperId);
        out.put("list", list);
        out.put("total", list.size());
        return out;
    }

    static Object validatePain(Object raw) {
        if (raw == null || (raw instanceof String && ((String) raw).isBlank())) return null;
        double value;
        try {
            value = raw instanceof Number
                    ? ((Number) raw).doubleValue()
                    : Double.parseDouble(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("pain 须为 0-10 的数字");
        }
        if (value < 0 || value > 10) {
            throw new IllegalArgumentException("pain 须在 0-10 之间");
        }
        return value == Math.rint(value) ? (Object) (long) value : value;
    }

    // ---------- 准备事项发布闭环 ----------

    /** 医护发布准备事项：1-20 项，version 递增，审计不记正文。 */
    public Map<String, Object> publishPrep(String token, String operId,
                                           Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        List<Document> items = validatePrepItems(body == null ? null : body.get("items"));
        String idemKey = MongoWrites.idempotencyKey(body);
        String docId = idemKey == null ? UUID.randomUUID().toString()
                : MongoWrites.deterministicId("prep_publication",
                        session.getString("staffId") + "/" + canonicalOperId, idemKey);
        // 版本递增并发：唯一索引 (operId,version) 下输家 duplicate key，
        // 回读最新版本重试（最多 5 次）；带 idempotencyKey 的重复发布
        // 直接返回已有版本，不再生成新版本。
        for (int attempt = 0; attempt < 5; attempt++) {
            Document latest = latestPublication(canonicalOperId);
            int version = latest == null || latest.getInteger("version") == null
                    ? 1 : latest.getInteger("version") + 1;
            String now = Instant.now().toString();
            Document doc = new Document()
                    .append("_id", docId)
                    .append("operId", canonicalOperId)
                    .append("items", items)
                    .append("publishedBy", session.getString("trueName"))
                    .append("staffId", session.getString("staffId"))
                    .append("publishedAt", now)
                    .append("version", version);
            if (idemKey != null) doc.append("idempotencyKey", idemKey);
            if (MongoWrites.insertIdempotent(
                    app.getCollection("prep_publications"), doc)) {
                audit("prep_publish", canonicalOperId, null,
                        session.getString("staffId"), session.getString("trueName"),
                        "v" + version);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("ok", true);
                out.put("operId", canonicalOperId);
                out.put("version", version);
                out.put("publishedBy", session.getString("trueName"));
                out.put("publishedAt", now);
                out.put("itemCount", items.size());
                out.put("duplicated", false);
                return out;
            }
            if (idemKey != null) {
                Document existing = app.findOne(
                        new Query(Criteria.where("_id").is(docId)),
                        Document.class, "prep_publications");
                if (existing != null) {
                    Map<String, Object> dup = new LinkedHashMap<>();
                    dup.put("ok", true);
                    dup.put("operId", canonicalOperId);
                    dup.put("version", existing.getInteger("version"));
                    dup.put("publishedBy", existing.getString("publishedBy"));
                    dup.put("publishedAt", existing.getString("publishedAt"));
                    Object existingItems = existing.get("items");
                    dup.put("itemCount", existingItems instanceof List
                            ? ((List<?>) existingItems).size() : items.size());
                    dup.put("duplicated", true);
                    return dup;
                }
            }
            // 无幂等键的版本冲突：循环重算版本重试。
        }
        throw new IllegalArgumentException("准备事项发布冲突，请刷新后重试");
    }

    /**
     * 医护查看准备发布：current 为最新版，history 为全部历史版本（倒序，上限 50），
     * 每版带患者确认状态/时间（按 publicationVersion 匹配；旧确认无版本字段，
     * 不归属到具体版本，仅保留在顶层 patientAckAt 兼容字段）。
     * 顶层 items/publishedBy/publishedAt/version/patientAckAt 为旧字段兼容。
     */
    public Map<String, Object> prepPublication(String token, String operId) {
        staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        List<Document> publications = app.find(new Query(
                        Criteria.where("operId").is(canonicalOperId))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC,
                                "version", "publishedAt"))
                        .limit(50),
                Document.class, "prep_publications");
        if (publications == null) publications = List.of();
        Map<Integer, String> ackByVersion = ackByVersion(canonicalOperId);
        List<Map<String, Object>> history = new ArrayList<>();
        for (Document pub : publications) {
            history.add(publicationView(pub, ackByVersion));
        }
        Document latest = publications.isEmpty() ? null : publications.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operId", canonicalOperId);
        out.put("items", latest == null ? List.of() : publicationItems(latest));
        out.put("publishedBy", latest == null ? null : latest.getString("publishedBy"));
        out.put("publishedAt", latest == null ? null : latest.getString("publishedAt"));
        out.put("version", latest == null ? null : latest.getInteger("version"));
        out.put("patientAckAt", patientAckAt(canonicalOperId));
        out.put("current", history.isEmpty() ? null : history.get(0));
        out.put("history", history);
        out.put("historyTotal", history.size());
        return out;
    }

    static Map<String, Object> publicationView(Document pub,
                                               Map<Integer, String> ackByVersion) {
        Integer version = pub.getInteger("version");
        String ackAt = version == null ? null : ackByVersion.get(version);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", version);
        m.put("publishedBy", pub.getString("publishedBy"));
        m.put("publishedAt", pub.getString("publishedAt"));
        m.put("items", publicationItems(pub));
        m.put("patientAckStatus", ackAt == null ? "pending" : "acknowledged");
        m.put("patientAckAt", ackAt);
        m.put("unreadCount", ackAt == null ? 1 : 0);
        return m;
    }

    /** 按发布版本索引患者确认时间（同版多条取最早确认）。 */
    private Map<Integer, String> ackByVersion(String operId) {
        Map<Integer, String> out = new LinkedHashMap<>();
        List<Document> acks = app.find(new Query(Criteria.where("operId").is(operId)
                        .and("publicationVersion").exists(true)),
                Document.class, "prep_acknowledgements");
        if (acks == null) return out;
        for (Document ack : acks) {
            Object v = ack.get("publicationVersion");
            String at = ack.getString("ackedAt");
            if (!(v instanceof Number) || at == null) continue;
            int version = ((Number) v).intValue();
            String prev = out.get(version);
            if (prev == null || at.compareTo(prev) < 0) out.put(version, at);
        }
        return out;
    }

    static List<Document> validatePrepItems(Object raw) {
        if (!(raw instanceof List) || ((List<?>) raw).isEmpty()) {
            throw new IllegalArgumentException("items 至少 1 项");
        }
        List<?> list = (List<?>) raw;
        if (list.size() > 20) {
            throw new IllegalArgumentException("items 不能超过 20 项");
        }
        List<Document> items = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map)) {
                throw new IllegalArgumentException("items 每项须为对象");
            }
            Map<?, ?> item = (Map<?, ?>) o;
            String title = item.get("title") == null
                    ? null : String.valueOf(item.get("title")).trim();
            String detail = item.get("detail") == null
                    ? null : String.valueOf(item.get("detail")).trim();
            if (title == null || title.isEmpty()) {
                throw new IllegalArgumentException("items 每项标题不能为空");
            }
            if (title.length() > 100) {
                throw new IllegalArgumentException("items 标题不能超过 100 字");
            }
            if (detail != null && detail.length() > 500) {
                throw new IllegalArgumentException("items 说明不能超过 500 字");
            }
            items.add(new Document()
                    .append("title", title)
                    .append("detail", detail == null || detail.isEmpty() ? null : detail));
        }
        return items;
    }

    private Document latestPublication(String operId) {
        List<Document> docs = app.find(new Query(Criteria.where("operId").is(operId))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "publishedAt"))
                        .limit(1),
                Document.class, "prep_publications");
        return docs == null || docs.isEmpty() ? null : docs.get(0);
    }

    static List<Map<String, Object>> publicationItems(Document publication) {
        List<Map<String, Object>> items = new ArrayList<>();
        Object raw = publication.get("items");
        if (raw instanceof List) {
            for (Object o : (List<?>) raw) {
                if (o instanceof Document) {
                    Document d = (Document) o;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("title", d.getString("title"));
                    m.put("detail", d.getString("detail"));
                    items.add(m);
                } else if (o instanceof Map) {
                    Map<?, ?> map = (Map<?, ?>) o;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("title", map.get("title") == null ? null : String.valueOf(map.get("title")));
                    m.put("detail", map.get("detail") == null ? null : String.valueOf(map.get("detail")));
                    items.add(m);
                }
            }
        }
        return items;
    }

    private String patientAckAt(String operId) {
        List<Document> docs = app.find(new Query(Criteria.where("operId").is(operId))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "ackedAt"))
                        .limit(1),
                Document.class, "prep_acknowledgements");
        return docs == null || docs.isEmpty() ? null : docs.get(0).getString("ackedAt");
    }

    // ---------- 通用 ----------

    private Document requireOperation(String operId) {
        if (operId == null || operId.isBlank()) throw new IllegalArgumentException("缺少 operId");
        Document op = patientService.findOperation(operId.trim());
        if (op == null) throw new ApiException(404, "手术记录不存在");
        return op;
    }

    private Document requireOwnedOperation(Document binding, String operId) {
        Document op = requireOperation(operId);
        if (!PatientService.ownsOperation(binding, op)) {
            throw new ApiException(403, "无权操作该手术");
        }
        return op;
    }

    private void audit(String action, String operId, String visitID,
                       String staffId, String staffName, String status) {
        Document doc = new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("action", action)
                .append("operId", operId)
                .append("createdAt", Instant.now().toString());
        if (visitID != null) doc.append("visitID", visitID);
        if (staffId != null) doc.append("staffId", staffId);
        if (staffName != null) doc.append("staffName", staffName);
        if (status != null) doc.append("status", status);
        app.getCollection("audit_logs").insertOne(doc);
    }

    private String str(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }
}
