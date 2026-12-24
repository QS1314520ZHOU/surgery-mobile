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

    /** 提交随访问卷（写入 surgery_mobile，不碰生产库）。 */
    public Map<String, Object> submitSurvey(String token, Map<String, Object> body) {
        Document b = patientService.requireBinding(token);
        Document doc = new Document()
                .append("token", token)
                .append("visitID", b.getString("visitID"))
                .append("name", b.getString("name"))
                .append("operId", body.get("operId"))
                .append("painScore", body.get("painScore"))
                .append("nausea", body.get("nausea"))
                .append("mobility", body.get("mobility"))
                .append("sleep", body.get("sleep"))
                .append("comment", body.get("comment"))
                .append("submittedAt", Instant.now().toString())
                .append("_id", UUID.randomUUID().toString());
        app.getCollection("patient_surveys").insertOne(doc);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("id", doc.getString("_id"));
        out.put("thanks", "已收到，祝早日康复");
        return out;
    }

    public Map<String, Object> surveys(String token) {
        Document b = patientService.requireBinding(token);
        List<Document> list = app.find(
                new Query(Criteria.where("visitID").is(b.getString("visitID"))),
                Document.class,
                "patient_surveys");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document d : list) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.getString("_id"));
            m.put("painScore", d.get("painScore"));
            m.put("comment", d.getString("comment"));
            m.put("submittedAt", d.getString("submittedAt"));
            out.add(m);
        }
        Map<String, Object> wrap = new LinkedHashMap<>();
        wrap.put("list", out);
        return wrap;
    }

    /** 解绑（仅删本地会话）。 */
    public Map<String, Object> unbind(String token) {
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
        List<Document> ops = ordb.find(
                new Query(Criteria.where("visitID").is(b.getString("visitID"))),
                Document.class, "operation");
        out.put("surgeryCount", ops.size());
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
