package com.hospital.surgerymobile.service;

import com.mongodb.client.model.UpdateOptions;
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
import java.util.Set;
import java.util.HashSet;

/** 医护端扩展：急诊看板、我的台次、术前核查、通知中心。 */
@Service
public class StaffExtrasService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final List<String> CHECK_ITEMS = List.of(
            "身份/腕带核对", "禁食禁饮确认", "过敏史复核",
            "麻醉方式知情", "术前用药确认", "设备与抢救车就绪");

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
        if (body == null) throw new IllegalArgumentException("缺少核查内容");
        String operId = body.get("operId") == null ? null : String.valueOf(body.get("operId")).trim();
        String item = body.get("item") == null ? null : String.valueOf(body.get("item")).trim();
        if (operId == null || operId.isBlank()) throw new IllegalArgumentException("缺少 operId");
        if (item == null || !CHECK_ITEMS.contains(item)) {
            throw new IllegalArgumentException("核查项不在白名单内");
        }
        if (patientService.findOperation(operId) == null) {
            throw new IllegalArgumentException("手术记录不存在");
        }
        boolean checked = Boolean.TRUE.equals(body.get("checked"));
        String now = Instant.now().toString();
        String role = session.getString("role");

        Query q = new Query(Criteria.where("operId").is(operId).and("item").is(item)
                .and("staffId").is(session.getString("staffId")));
        Document existing = app.findOne(q, Document.class, "preop_checks");
        if (existing != null) {
            existing.put("checked", checked);
            existing.put("staffName", session.getString("trueName"));
            existing.put("stage", "术前");
            existing.put("role", role);
            existing.put("updatedAt", now);
            app.getCollection("preop_checks").replaceOne(q.getQueryObject(), existing);
        } else {
            Document doc = new Document()
                    .append("_id", UUID.randomUUID().toString())
                    .append("operId", operId)
                    .append("item", item)
                    .append("checked", checked)
                    .append("staffId", session.getString("staffId"))
                    .append("staffName", session.getString("trueName"))
                    .append("stage", "术前")
                    .append("role", role)
                    .append("updatedAt", now);
            app.getCollection("preop_checks").insertOne(doc);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("item", item);
        out.put("checked", checked);
        out.put("staffName", session.getString("trueName"));
        out.put("updatedAt", now);
        out.put("stage", "术前");
        out.put("role", role);
        return out;
    }

    public Map<String, Object> listChecks(String token, String operId) {
        staffService.requireStaff(token);
        List<Document> docs = app.find(new Query(Criteria.where("operId").is(operId)),
                Document.class, "preop_checks");
        List<Map<String, Object>> list = new ArrayList<>();
        for (Document d : docs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("item", d.getString("item"));
            m.put("checked", Boolean.TRUE.equals(d.getBoolean("checked")));
            m.put("staffName", d.getString("staffName"));
            m.put("updatedAt", d.getString("updatedAt"));
            m.put("stage", d.getString("stage") != null ? d.getString("stage") : "术前");
            m.put("role", d.getString("role"));
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("items", CHECK_ITEMS);
        return out;
    }

    /**
     * 消息与待办：确定性 ID，处理状态存自有库 staff_task_processes。
     * 核查提醒仅针对今日未完成且核查未齐的台次逐台生成，不冒充。
     */
    public Map<String, Object> notifications(String token) {
        Document session = staffService.requireStaff(token);
        String today = LocalDate.now(ZONE).toString();
        List<Map<String, Object>> list = new ArrayList<>();

        Map<String, Object> schedule = staffService.schedule(token, null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) schedule.get("list");
        int urgent = 0;
        int pending = 0;
        for (Map<String, Object> r : rows) {
            if (Boolean.TRUE.equals(r.get("urgent"))) urgent++;
            if (!"已完成".equals(String.valueOf(r.get("phaseLabel")))) pending++;
        }
        String dayStart = LocalDate.now(ZONE).atStartOfDay(ZONE).toInstant().toString();
        if (urgent > 0) {
            list.add(note("staff-urgent-" + today, "今日急诊 " + urgent + " 台",
                    "请优先关注绿色通道与接台", "high", dayStart,
                    "今日排班", null, session.getString("trueName")));
        }
        if (pending > 0) {
            list.add(note("staff-pending-" + today, "未完成台次 " + pending,
                    "查看今日排班推进", "mid", dayStart,
                    "今日排班", null, session.getString("trueName")));
        }
        // 术前核查待办：逐台核对 preop_checks，未齐才提醒
        for (Map<String, Object> r : rows) {
            if ("已完成".equals(String.valueOf(r.get("phaseLabel")))) continue;
            String operId = r.get("operId") == null ? null : String.valueOf(r.get("operId"));
            if (operId == null) continue;
            Set<String> done = checkedItems(operId);
            if (done.size() < CHECK_ITEMS.size()) {
                String time = dayStart;
                Object planTime = r.get("planTime");
                if (planTime instanceof java.util.Date) {
                    time = ((java.util.Date) planTime).toInstant().toString();
                } else if (planTime instanceof Instant) {
                    time = planTime.toString();
                } else if (planTime != null) {
                    try {
                        time = Instant.parse(String.valueOf(planTime)).toString();
                    } catch (Exception ignored) {
                        time = dayStart;
                    }
                }
                list.add(note("staff-check-" + operId,
                        "术前核查未完成：" + r.get("name"),
                        "已完成 " + done.size() + "/" + CHECK_ITEMS.size()
                                + " 项，打开患者详情继续核查",
                        "mid", time, "术前核查", operId, session.getString("trueName")));
            }
        }

        // 合并处理状态
        List<String> taskIds = new ArrayList<>();
        for (Map<String, Object> m : list) taskIds.add(String.valueOf(m.get("id")));
        Map<String, Document> processed = new LinkedHashMap<>();
        for (Document d : app.find(new Query(Criteria.where("taskId").in(taskIds)),
                Document.class, "staff_task_processes")) {
            if (d.getString("taskId") != null) processed.put(d.getString("taskId"), d);
        }
        int pendingCount = 0;
        for (Map<String, Object> m : list) {
            Document done = processed.get(String.valueOf(m.get("id")));
            if (done != null) {
                m.put("status", "processed");
                m.put("processedBy", done.getString("processedBy"));
                m.put("processedAt", done.getString("processedAt"));
            } else {
                pendingCount++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("pendingCount", pendingCount);
        return out;
    }

    private Set<String> checkedItems(String operId) {
        Set<String> done = new HashSet<>();
        for (Document d : app.find(new Query(Criteria.where("operId").is(operId)),
                Document.class, "preop_checks")) {
            if (Boolean.TRUE.equals(d.getBoolean("checked"))
                    && CHECK_ITEMS.contains(d.getString("item"))) {
                done.add(d.getString("item"));
            }
        }
        return done;
    }

    /** 处理待办：taskId 唯一，幂等。 */
    public Map<String, Object> processNotification(String token, String taskId,
                                                   Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("缺少待办 id");
        }
        String noteText = body == null || body.get("note") == null
                ? null : String.valueOf(body.get("note"));
        Document filter = new Document("taskId", taskId.trim());
        Document insert = new Document(filter)
                .append("processedBy", session.getString("trueName"))
                .append("staffId", session.getString("staffId"))
                .append("processedAt", Instant.now().toString());
        if (noteText != null) insert.append("note", noteText);
        app.getCollection("staff_task_processes").updateOne(filter,
                new Document("$setOnInsert", insert),
                new UpdateOptions().upsert(true));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("status", "processed");
        return out;
    }

    private Map<String, Object> note(String id, String title, String body, String level,
                                     String time, String source, String operId, String assignee) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("title", title);
        m.put("body", body);
        m.put("level", level);
        m.put("levelLabel", "high".equals(level) ? "高" : "mid".equals(level) ? "中" : "低");
        m.put("time", time);
        m.put("source", source);
        m.put("status", "pending");
        m.put("operId", operId);
        m.put("assignee", assignee);
        m.put("processedBy", null);
        m.put("processedAt", null);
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
