package com.hospital.surgerymobile.service;

import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 医护端扩展：急诊看板、我的台次、术前核查、通知中心。 */
@Service
public class StaffExtrasService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final MongoTemplate ordb;
    private final MongoTemplate app;
    private final ProgressService progress;
    private final StaffService staffService;
    private final PatientService patientService;

    public StaffExtrasService(MongoTemplate ordbTemplate, MongoTemplate appTemplate,
                              ProgressService progress, StaffService staffService,
                              PatientService patientService) {
        this.ordb = ordbTemplate;
        this.app = appTemplate;
        this.progress = progress;
        this.staffService = staffService;
        this.patientService = patientService;
    }

    /** 急诊看板：近 N 天急诊手术。 */
    public Map<String, Object> emergencyBoard(String token) {
        staffService.requireStaff(token);
        Instant from = LocalDate.now(ZONE).minusDays(7).atStartOfDay(ZONE).toInstant();
        List<Document> ops = ordb.find(new Query(Criteria.where("appliedInfo.type").is("urgent")
                        .and("createTime").gte(java.util.Date.from(from))),
                Document.class, "operation");
        List<Map<String, Object>> list = new ArrayList<>();
        for (Document op : ops) {
            list.add(rowOf(op));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", list.size());
        return out;
    }

    /** 我的台次：按麻醉医生/手术医生名或 id 匹配（宽松）。 */
    public Map<String, Object> myCases(String token) {
        Document session = staffService.requireStaff(token);
        String name = session.getString("trueName");
        String staffId = session.getString("staffId");

        Instant from = LocalDate.now(ZONE).minusDays(3).atStartOfDay(ZONE).toInstant();
        List<Document> ops = ordb.find(new Query(Criteria.where("createTime")
                        .gte(java.util.Date.from(from))),
                Document.class, "operation");
        List<Map<String, Object>> list = new ArrayList<>();
        for (Document op : ops) {
            Document applied = op.get("appliedInfo", Document.class);
            Document schedule = op.get("schedule", Document.class);
            boolean hit = false;
            if (applied != null) {
                for (String k : new String[]{"applyDoctorName", "operDoctor1", "doctor1Name"}) {
                    Object v = applied.get(k);
                    if (v != null && name != null && String.valueOf(v).contains(name)) hit = true;
                    if (v != null && staffId != null && staffId.equals(String.valueOf(v))) hit = true;
                }
            }
            if (schedule != null) {
                for (String k : new String[]{"mazuiDoctor", "mazuiDoc1", "editor"}) {
                    Object v = schedule.get(k);
                    if (v != null && name != null && String.valueOf(v).contains(name)) hit = true;
                }
            }
            // 麻醉单人员
            String id = ProgressService.idToString(op.get("_id"));
            if (!hit && id != null && id.matches("[0-9a-fA-F]{24}")) {
                Document mz = ordb.findOne(new Query(Criteria.where("operId").is(id)
                        .andOperator(new Criteria().orOperator(
                                Criteria.where("mazuiDoc1").is(staffId),
                                Criteria.where("mazuiDoc1").is(name),
                                Criteria.where("operDoctor1").is(staffId),
                                Criteria.where("operDoctor1").is(name)
                        ))), Document.class, "mazuiDan");
                if (mz != null) hit = true;
            }
            if (hit) list.add(rowOf(op));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", list.size());
        out.put("staffName", name);
        return out;
    }

    /** 术前核查勾选（写 surgery_mobile.preop_checks，不写生产库）。 */
    public Map<String, Object> saveCheck(String token, Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        String operId = String.valueOf(body.get("operId"));
        String item = String.valueOf(body.get("item"));
        boolean checked = Boolean.TRUE.equals(body.get("checked"));

        Query q = new Query(Criteria.where("operId").is(operId).and("item").is(item)
                .and("staffId").is(session.getString("staffId")));
        Document existing = app.findOne(q, Document.class, "preop_checks");
        if (existing != null) {
            existing.put("checked", checked);
            existing.put("updatedAt", Instant.now().toString());
            app.getCollection("preop_checks").replaceOne(q.getQueryObject(), existing);
        } else {
            Document doc = new Document()
                    .append("_id", UUID.randomUUID().toString())
                    .append("operId", operId)
                    .append("item", item)
                    .append("checked", checked)
                    .append("staffId", session.getString("staffId"))
                    .append("staffName", session.getString("trueName"))
                    .append("updatedAt", Instant.now().toString());
            app.getCollection("preop_checks").insertOne(doc);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    public Map<String, Object> listChecks(String token, String operId) {
        staffService.requireStaff(token);
        List<Document> list = app.find(new Query(Criteria.where("operId").is(operId)),
                Document.class, "preop_checks");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        return out;
    }

    /** 通知中心：基于今日数据生成待办提醒。 */
    public Map<String, Object> notifications(String token) {
        staffService.requireStaff(token);
        List<Map<String, Object>> list = new ArrayList<>();

        Map<String, Object> today = staffService.schedule(token, null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) today.get("list");
        int urgent = 0;
        int pending = 0;
        for (Map<String, Object> r : rows) {
            if (Boolean.TRUE.equals(r.get("urgent"))) urgent++;
            String ph = String.valueOf(r.get("phaseLabel"));
            if (!"已完成".equals(ph)) pending++;
        }
        if (urgent > 0) {
            list.add(note("urgent", "今日急诊 " + urgent + " 台", "请优先关注绿色通道与接台", "high"));
        }
        if (pending > 0) {
            list.add(note("pending", "未完成台次 " + pending, "查看今日排班推进", "mid"));
        }
        Map<String, Object> stats = staffService.stats(token);
        Object total = stats.get("operationTotal");
        list.add(note("stat", "系统手术总量 " + total, "质控看板已更新", "low"));

        // 术前核查未完成提醒（取最近一台未完成）
        if (!rows.isEmpty()) {
            Map<String, Object> next = rows.get(0);
            list.add(note("check", "术前核查：" + next.get("name"),
                    "打开患者详情完成核查项", "mid"));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        return out;
    }

    private Map<String, Object> note(String type, String title, String body, String level) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", UUID.randomUUID().toString());
        m.put("type", type);
        m.put("title", title);
        m.put("body", body);
        m.put("level", level);
        m.put("time", Instant.now().toString());
        return m;
    }

    private Map<String, Object> rowOf(Document op) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("operId", ProgressService.idToString(op.get("_id")));
        Document patient = op.get("patient", Document.class);
        Document applied = op.get("appliedInfo", Document.class);
        Document schedule = op.get("schedule", Document.class);
        if (patient != null) {
            row.put("name", patient.getString("name"));
            row.put("sex", patient.getString("sex"));
            row.put("strAge", patient.getString("strAge"));
        }
        row.put("visitID", op.getString("visitID"));
        if (applied != null) {
            row.put("urgent", "urgent".equals(applied.getString("type")));
            row.put("operName", applied.getString("nishiOper"));
            row.put("srcDeptName", applied.getString("srcDeptName"));
            row.put("shuQianZhenDuan", applied.getString("shuQianZhenDuan"));
            row.put("applyTime", applied.get("applyTime"));
        }
        if (schedule != null) {
            row.put("planTime", schedule.get("planTime"));
            row.put("operRoom", schedule.getString("operRoom"));
            row.put("mazuiMethod", schedule.getString("mazuiMethod"));
        }
        row.put("phaseLabel", progress.buildTimeline(op).get("phaseLabel"));
        return row;
    }
}
