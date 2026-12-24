package com.hospital.surgerymobile.service;

import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 病人端扩展：访视摘要、家属等候、随访问卷、绑定管理。 */
@Service
public class PatientExtrasService {

    private final MongoTemplate ordb;
    private final MongoTemplate app;
    private final PatientService patientService;
    private final ProgressService progress;
    private final PatientFlowService flow;

    public PatientExtrasService(MongoTemplate ordbTemplate, MongoTemplate appTemplate,
                                PatientService patientService, ProgressService progress,
                                PatientFlowService flow) {
        this.ordb = ordbTemplate;
        this.app = appTemplate;
        this.patientService = patientService;
        this.progress = progress;
        this.flow = flow;
    }

    /** 术前访视摘要：麻醉单关键项 + 术前检验。 */
    public Map<String, Object> consult(String token, String operId) {
        Document b = patientService.requireBinding(token);
        Document op = patientService.findOperation(operId);
        if (op == null) throw new IllegalArgumentException("手术记录不存在");
        if (!b.getString("visitID").equals(op.getString("visitID"))) {
            throw new SecurityException("无权查看");
        }
        String id = ProgressService.idToString(op.get("_id"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operId", id);
        out.put("patient", patientService.profile(op));

        Document applied = op.get("appliedInfo", Document.class);
        if (applied != null) {
            out.put("operName", applied.getString("nishiOper"));
            out.put("diagnosis", applied.getString("shuQianZhenDuan"));
            out.put("mazuiMethodHis", applied.getString("mazuiMethodHis"));
            out.put("operLevel", applied.getString("operLevel"));
        }

        List<Map<String, Object>> anes = new ArrayList<>();
        List<Map<String, Object>> labs = new ArrayList<>();
        if (id != null && id.matches("[0-9a-fA-F]{24}")) {
            Document mz = ordb.findOne(new Query(Criteria.where("operId").is(id)), Document.class, "mazuiDan");
            if (mz != null) {
                anes.add(kv("ASA 分级", mz.getString("asa")));
                anes.add(kv("麻醉方式", mz.getString("mazuiMethod")));
                anes.add(kv("体位", mz.getString("bodyPosition")));
                anes.add(kv("术前禁食", mz.getString("shuQianJinShi")));
                anes.add(kv("麻醉效果", mz.getString("mazuiXiaoGuo")));
            }
            Document sq = ordb.findOne(new Query(Criteria.where("operId").is(id)), Document.class, "shuQianDan");
            if (sq != null) {
                Document lis = sq.get("shuQianLisData", Document.class);
                if (lis != null) {
                    Document data = lis.get("data", Document.class);
                    if (data != null) {
                        for (String k : data.keySet()) {
                            Object v = data.get(k);
                            if (v instanceof Document) {
                                Document vd = (Document) v;
                                String val = first(vd.getString("value"), vd.getString("text"), vd.getString("result"));
                                if (val != null && !val.isBlank()) labs.add(kv(k, val));
                            }
                        }
                    }
                }
            }
        }
        out.put("anesSummary", anes);
        out.put("labs", labs);
        out.put("note", "摘要仅供了解，完整文书以 PC 端与病房交代为准");
        return out;
    }

    /** 家属等候视图：脱敏进度（对齐等候大屏字段白名单思路）。 */
    public Map<String, Object> waiting(String token, String operId) {
        Document b = patientService.requireBinding(token);
        Document op = patientService.findOperation(operId);
        if (op == null) throw new IllegalArgumentException("手术记录不存在");
        if (!b.getString("visitID").equals(op.getString("visitID"))) {
            throw new SecurityException("无权查看");
        }
        Map<String, Object> t = progress.buildTimeline(op);
        Document patient = op.get("patient", Document.class);
        Document applied = op.get("appliedInfo", Document.class);
        Document schedule = op.get("schedule", Document.class);

        String name = patient == null ? "" : patient.getString("name");
        String masked = maskName(name);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("maskedName", masked);
        out.put("phaseLabel", t.get("phaseLabel"));
        out.put("phase", t.get("phase"));
        out.put("operRoom", t.get("operRoom"));
        out.put("operIndex", t.get("operIndex"));
        out.put("planTime", t.get("planTime"));
        out.put("estimatedEndTime", t.get("estimatedEndTime"));
        out.put("urgent", t.get("urgent"));
        // 家属屏不展示诊断细节
        if (applied != null) {
            out.put("srcDeptName", applied.getString("srcDeptName"));
        }
        if (schedule != null) {
            out.put("scheduleFlag", schedule.getString("flag"));
        }
        List<Map<String, Object>> nodes = new ArrayList<>();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> raw = (List<Map<String, Object>>) t.get("nodes");
        if (raw != null) {
            for (Map<String, Object> n : raw) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("label", n.get("label"));
                m.put("done", n.get("done"));
                m.put("time", n.get("time"));
                nodes.add(m);
            }
        }
        out.put("nodes", nodes);
        out.put("updatedAt", Instant.now().toString());
        return out;
    }

    private String maskName(String name) {
        if (name == null || name.isEmpty()) return "—";
        if (name.length() == 1) return name + "*";
        if (name.length() == 2) return name.charAt(0) + "*";
        return name.charAt(0) + "**" + name.charAt(name.length() - 1);
    }

    /**
     * 提交随访问卷（写入 surgery_mobile，不碰生产库）。
     * 校验 operId 属于当前绑定患者；idempotencyKey 去重，重复提交返回已有记录。
     * 不保存 token 明文。
     */
    public Map<String, Object> submitSurvey(String token, Map<String, Object> body) {
        Document b = patientService.requireBinding(token);
        if (body == null) throw new IllegalArgumentException("缺少问卷内容");
        String operId = body.get("operId") == null ? null : String.valueOf(body.get("operId")).trim();
        if (operId == null || operId.isBlank()) {
            throw new IllegalArgumentException("请选择手术后提交随访");
        }
        Document op = patientService.findOperation(operId);
        if (op == null) throw new IllegalArgumentException("手术记录不存在");
        if (!b.getString("visitID").equals(op.getString("visitID"))) {
            throw new SecurityException("无权为该手术提交随访");
        }
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        String idempotencyKey = body.get("idempotencyKey") == null
                ? null : String.valueOf(body.get("idempotencyKey")).trim();
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Document existing = app.findOne(new Query(Criteria.where("visitID").is(b.getString("visitID"))
                            .and("idempotencyKey").is(idempotencyKey)),
                    Document.class, "patient_surveys");
            if (existing != null) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("ok", true);
                out.put("id", existing.getString("_id"));
                out.put("duplicated", true);
                out.put("thanks", "已收到，祝早日康复");
                return out;
            }
        }
        String now = Instant.now().toString();
        Document doc = new Document()
                .append("visitID", b.getString("visitID"))
                .append("name", b.getString("name"))
                .append("operId", canonicalOperId)
                .append("painScore", firstNonNull(body.get("painScore"), body.get("pain")))
                .append("pain", firstNonNull(body.get("pain"), body.get("painScore")))
                .append("nausea", body.get("nausea"))
                .append("mobility", firstNonNull(body.get("mobility"), body.get("activity")))
                .append("activity", firstNonNull(body.get("activity"), body.get("mobility")))
                .append("sleep", body.get("sleep"))
                .append("comment", firstNonNull(body.get("comment"), body.get("note")))
                .append("note", firstNonNull(body.get("note"), body.get("comment")))
                .append("submittedAt", now)
                .append("createdAt", now)
                .append("_id", UUID.randomUUID().toString());
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            doc.append("idempotencyKey", idempotencyKey);
        }
        app.getCollection("patient_surveys").insertOne(doc);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("id", doc.getString("_id"));
        out.put("duplicated", false);
        out.put("thanks", "已收到，祝早日康复");
        return out;
    }

    private Object firstNonNull(Object a, Object b) {
        return a != null ? a : b;
    }

    public Map<String, Object> surveys(String token) {
        Document b = patientService.requireBinding(token);
        List<Document> list = app.find(
                new Query(Criteria.where("visitID").is(b.getString("visitID")))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "submittedAt")),
                Document.class,
                "patient_surveys");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document d : list) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.getString("_id"));
            m.put("operId", d.get("operId"));
            m.put("painScore", firstNonNull(d.get("painScore"), d.get("pain")));
            m.put("pain", firstNonNull(d.get("pain"), d.get("painScore")));
            m.put("nausea", d.get("nausea"));
            m.put("mobility", firstNonNull(d.get("mobility"), d.get("activity")));
            m.put("activity", firstNonNull(d.get("activity"), d.get("mobility")));
            m.put("sleep", d.get("sleep"));
            m.put("comment", firstNonNull(d.get("comment"), d.get("note")));
            m.put("note", firstNonNull(d.get("note"), d.get("comment")));
            m.put("submittedAt", d.getString("submittedAt"));
            m.put("createdAt", d.getString("createdAt") != null
                    ? d.getString("createdAt") : d.getString("submittedAt"));
            out.add(m);
        }
        Map<String, Object> wrap = new LinkedHashMap<>();
        wrap.put("list", out);
        wrap.put("total", out.size());
        return wrap;
    }

    /** 解绑：先校验 token 有效，写审计（不记录 token 明文），再删本地会话。 */
    public Map<String, Object> unbind(String token) {
        Document b = patientService.requireBinding(token);
        app.getCollection("audit_logs").insertOne(new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("action", "patient_unbind")
                .append("visitID", b.getString("visitID"))
                .append("createdAt", Instant.now().toString()));
        app.getCollection("bindings").deleteMany(new Document("token", token));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    public Map<String, Object> profileCard(String token) {
        Document b = patientService.requireBinding(token);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", b.getString("name"));
        out.put("visitID", b.getString("visitID"));
        out.put("patientID", b.getString("patientID"));
        out.put("boundAt", b.getString("createdAt"));
        out.put("bindingStatus", "bound");
        List<Document> ops = ordb.find(
                new Query(Criteria.where("visitID").is(b.getString("visitID"))),
                Document.class, "operation");
        out.put("surgeryCount", ops.size());
        out.put("surveyCount", app.count(
                new Query(Criteria.where("visitID").is(b.getString("visitID"))),
                "patient_surveys"));
        Object unread = flow.richMessages(token).get("unreadCount");
        out.put("unreadCount", unread == null ? 0 : unread);
        return out;
    }

    private Map<String, Object> kv(String k, String v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", k);
        m.put("value", v);
        return m;
    }

    private String first(String... vals) {
        for (String v : vals) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }
}
