package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.security.StaffIdentity;

import org.springframework.beans.factory.annotation.Qualifier;

import com.hospital.surgerymobile.model.ApiException;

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
import java.util.Comparator;
import java.util.HashMap;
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
    private final LlmService llm;

    @org.springframework.beans.factory.annotation.Autowired
    public StaffExtrasService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                              ProgressService progress, StaffService staffService,
                              PatientService patientService, LlmService llm) {
        this.ordb = ordbTemplate;
        this.app = appTemplate;
        this.progress = progress;
        this.staffService = staffService;
        this.patientService = patientService;
        this.llm = llm == null ? LlmService.disabled() : llm;
    }

    public StaffExtrasService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                              ProgressService progress, StaffService staffService,
                              PatientService patientService) {
        this(ordbTemplate, appTemplate, progress, staffService, patientService,
                LlmService.disabled());
    }

    /** 急诊看板：近 N 天急诊手术（安全上限 1000，命中时 truncated=true）。 */
    public Map<String, Object> emergencyBoard(String token) {
        staffService.requireStaff(token);
        Instant from = LocalDate.now(ZONE).minusDays(7).atStartOfDay(ZONE).toInstant();
        List<Document> ops = ordb.find(new Query(Criteria.where("appliedInfo.type").is("urgent")
                        .and("createTime").gte(java.util.Date.from(from)))
                        .limit(1000),
                Document.class, "operation");
        List<Map<String, Object>> timelines = progress.buildTimelines(ops);
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            list.add(rowOf(ops.get(i), timelines.get(i).get("phaseLabel")));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", list.size());
        out.put("truncated", ops.size() >= 1000);
        return out;
    }

    /**
     * 我的台次：按麻醉医生/手术医生名或 id 匹配（宽松）。
     * 原实现拉近 3 天全部手术到内存逐台过滤、未命中再逐台查 mazuiDan（N+1）；
     * 改为先按人员条件批量查 mazuiDan 命中 operId，再把姓名/工号条件
     * 下推到 operation 查询，内存只做最终复核（口径不变）。
     */
    public Map<String, Object> myCases(String token) {
        Document session = staffService.requireStaff(token);
        String name = session.getString("trueName");
        String staffId = session.getString("staffId");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("staffName", name);
        if ((name == null || name.isBlank())
                && (staffId == null || staffId.isBlank())) {
            out.put("list", List.of());
            out.put("total", 0);
            out.put("truncated", false);
            return out;
        }

        // 1) 麻醉单人员命中（一次查询，仅取 operId）
        List<Criteria> person = new ArrayList<>();
        if (staffId != null && !staffId.isBlank()) {
            person.add(Criteria.where("mazuiDoc1").is(staffId));
            person.add(Criteria.where("operDoctor1").is(staffId));
        }
        if (name != null && !name.isBlank()) {
            person.add(Criteria.where("mazuiDoc1").is(name));
            person.add(Criteria.where("operDoctor1").is(name));
        }
        Set<String> mazuiHitIds = new HashSet<>();
        if (!person.isEmpty()) {
            Query mzQuery = new Query(new Criteria().orOperator(
                    person.toArray(new Criteria[0]))).limit(1000);
            mzQuery.fields().include("operId");
            List<Document> mzDocs = ordb.find(mzQuery, Document.class, "mazuiDan");
            if (mzDocs != null) {
                for (Document mz : mzDocs) {
                    if (mz.getString("operId") != null) {
                        mazuiHitIds.add(mz.getString("operId"));
                    }
                }
            }
        }

        // 2) operation 条件 下推：applied/schedule 姓名（正则包含为超集预过滤，
        //    内存按姓名全等复核）或工号相等，或 _id 命中麻醉单集合。
        List<Criteria> any = new ArrayList<>();
        for (String k : new String[]{"applyDoctorName", "operDoctor1", "doctor1Name"}) {
            if (name != null && !name.isBlank()) {
                any.add(Criteria.where("appliedInfo." + k)
                        .regex(java.util.regex.Pattern.quote(name)));
            }
            if (staffId != null && !staffId.isBlank()) {
                any.add(Criteria.where("appliedInfo." + k).is(staffId));
            }
        }
        if (name != null && !name.isBlank()) {
            for (String k : new String[]{"mazuiDoctor", "mazuiDoc1", "editor"}) {
                any.add(Criteria.where("schedule." + k)
                        .regex(java.util.regex.Pattern.quote(name)));
            }
        }
        if (!mazuiHitIds.isEmpty()) {
            List<org.bson.types.ObjectId> oids = new ArrayList<>();
            for (String id : mazuiHitIds) {
                if (id.matches("[0-9a-fA-F]{24}")) {
                    oids.add(new org.bson.types.ObjectId(id));
                }
            }
            if (!oids.isEmpty()) any.add(Criteria.where("_id").in(oids));
            any.add(Criteria.where("_id").in(new ArrayList<>(mazuiHitIds)));
        }

        Instant from = LocalDate.now(ZONE).minusDays(3).atStartOfDay(ZONE).toInstant();
        List<Document> ops = any.isEmpty() ? List.of()
                : ordb.find(new Query(new Criteria().andOperator(
                                Criteria.where("createTime")
                                        .gte(java.util.Date.from(from)),
                                new Criteria().orOperator(
                                        any.toArray(new Criteria[0]))))
                                .limit(1000),
                        Document.class, "operation");

        List<Document> hitOps = new ArrayList<>();
        for (Document op : ops) {
            Document applied = op.get("appliedInfo", Document.class);
            Document schedule = op.get("schedule", Document.class);
            boolean hit = false;
            if (applied != null) {
                for (String k : new String[]{"applyDoctorName", "operDoctor1", "doctor1Name"}) {
                    Object v = applied.get(k);
                    if (v != null && name != null && nameMatchesPersonnel(name, String.valueOf(v))) hit = true;
                    if (v != null && staffId != null && staffId.equals(String.valueOf(v))) hit = true;
                }
            }
            if (schedule != null) {
                for (String k : new String[]{"mazuiDoctor", "mazuiDoc1", "editor"}) {
                    Object v = schedule.get(k);
                    if (v != null && name != null && nameMatchesPersonnel(name, String.valueOf(v))) hit = true;
                }
            }
            String id = ProgressService.idToString(op.get("_id"));
            if (!hit && id != null && mazuiHitIds.contains(id)) hit = true;
            if (hit) hitOps.add(op);
        }
        List<Map<String, Object>> timelines = progress.buildTimelines(hitOps);
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < hitOps.size(); i++) {
            list.add(rowOf(hitOps.get(i), timelines.get(i).get("phaseLabel")));
        }
        out.put("list", list);
        out.put("total", list.size());
        out.put("truncated", ops.size() >= 1000);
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
        Document op = patientService.findOperation(operId);
        if (op == null) {
            throw new ApiException(404, "手术记录不存在");
        }
        // 规范化 operId：同一台手术不同 id 形态（ObjectId/字符串/operId 字段）
        // 不再各写一份核查记录（患者端 staffVerifiedAt 按规范 id 查询）。
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        boolean checked = Boolean.TRUE.equals(body.get("checked"));
        String now = Instant.now().toString();
        String role = session.getString("role");

        // 原子 upsert 代替查后插/整文档替换：并发勾选同一项不重复、不丢字段，
        // 唯一索引 (operId,item,staffId) 下输家 duplicate key 重试收敛。
        Document filter = new Document("operId", canonicalOperId)
                .append("item", item)
                .append("staffId", session.getString("staffId"));
        MongoWrites.upsert(app.getCollection("preop_checks"), filter,
                new Document("$set", new Document()
                        .append("checked", checked)
                        .append("staffName", session.getString("trueName"))
                        .append("stage", "术前")
                        .append("role", role)
                        .append("updatedAt", now))
                        .append("$setOnInsert", new Document(filter)
                                .append("_id", UUID.randomUUID().toString())));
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
        Document op = operId == null ? null : patientService.findOperation(operId);
        String canonicalOperId = op == null ? operId
                : ProgressService.idToString(op.get("_id"));
        List<Document> docs = app.find(
                new Query(Criteria.where("operId").is(canonicalOperId)),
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
                    "急诊", null, session.getString("trueName")));
        }
        if (pending > 0) {
            list.add(note("staff-pending-" + today, "未完成台次 " + pending,
                    "查看今日排班推进", "mid", dayStart,
                    "今日排班", null, session.getString("trueName")));
        }
        // 术前核查待办：preop_checks 一次 $in 批量取（原逐台查询），未齐才提醒；
        // 同一份结果复用给下方 incompleteToday，避免重复查同一集合。
        List<String> todayOperIds = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (r.get("operId") != null) {
                todayOperIds.add(String.valueOf(r.get("operId")));
            }
        }
        Map<String, Set<String>> checksByOper = checkedItemsByOper(todayOperIds);
        for (Map<String, Object> r : rows) {
            if ("已完成".equals(String.valueOf(r.get("phaseLabel")))) continue;
            String operId = r.get("operId") == null ? null : String.valueOf(r.get("operId"));
            if (operId == null) continue;
            Set<String> done = checksByOper.getOrDefault(operId, Set.of());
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

        // 术后访视待处理汇总（只一条，避免刷屏）
        List<Map<String, Object>> visitPending = new ArrayList<>();
        for (Map<String, Object> row : visitRows()) {
            if ("pending".equals(row.get("visitStatus"))) visitPending.add(row);
        }
        if (!visitPending.isEmpty()) {
            Object firstOper = visitPending.get(0).get("operId");
            Instant earliestPlan = null;
            for (Map<String, Object> row : visitPending) {
                Instant plan = ProgressService.toInstantValue(row.get("planTime"));
                if (plan != null && (earliestPlan == null || plan.isBefore(earliestPlan))) {
                    earliestPlan = plan;
                }
            }
            list.add(note("staff-visit-pending-" + today,
                    "术后访视待处理 " + visitPending.size() + " 台",
                    "近7天已完成手术中有 " + visitPending.size()
                            + " 台尚未完成术后访视，打开术后访视列表分配/记录",
                    "mid", dayStart, "术后访视",
                    firstOper == null ? null : String.valueOf(firstOper),
                    session.getString("trueName"), earliestPlan));
        }

        // 交接班待确认汇总（只一条；ID 含最新交接 id，新交接到达会重新提醒）
        String me = session.getString("trueName");
        String myStaffId = session.getString("staffId");
        if (me != null && !me.isBlank()) {
            Criteria receiver =
                    StaffHandoverService.receiverCriteria(me, myStaffId);
            List<Document> pendingHandovers = app.find(new Query(
                            new Criteria().andOperator(receiver,
                                    Criteria.where("status").is("pending")))
                            .with(org.springframework.data.domain.Sort.by(
                                    org.springframework.data.domain.Sort.Direction.DESC, "createdAt"))
                            .limit(50),
                    Document.class, "staff_handovers");
            if (!pendingHandovers.isEmpty()) {
                Document latest = pendingHandovers.get(0);
                boolean anyHigh = false;
                String firstOperId = null;
                int itemCount = 0;
                for (Document h : pendingHandovers) {
                    Object rawItems = h.get("items");
                    if (rawItems instanceof List) {
                        for (Object o : (List<?>) rawItems) {
                            if (o instanceof Document) {
                                itemCount++;
                                Document item = (Document) o;
                                if ("high".equals(item.getString("priority"))) anyHigh = true;
                                if (firstOperId == null && item.getString("operId") != null) {
                                    firstOperId = item.getString("operId");
                                }
                            }
                        }
                    }
                }
                String latestId = latest.getString("id") != null
                        ? latest.getString("id") : String.valueOf(latest.get("_id"));
                Instant earliestCreated = null;
                for (Document h : pendingHandovers) {
                    Instant created = ProgressService.toInstantValue(h.getString("createdAt"));
                    if (created != null && (earliestCreated == null
                            || created.isBefore(earliestCreated))) {
                        earliestCreated = created;
                    }
                }
                list.add(note("staff-handover-pending-" + latestId,
                        "交接班待确认 " + pendingHandovers.size() + " 份",
                        "共 " + itemCount + " 项交接事项待你确认，打开交接班列表查看并确认",
                        anyHigh ? "high" : "mid",
                        latest.getString("createdAt") != null
                                ? latest.getString("createdAt") : dayStart,
                        "交接班", firstOperId, me, earliestCreated));
            }
        }

        // 术前资料完整性缺项汇总（今日待接手术，只一条）
        List<Map<String, Object>> incomplete = incompleteToday(rows, checksByOper);
        if (!incomplete.isEmpty()) {
            Map<String, Object> first = incomplete.get(0);
            int missingTotal = 0;
            Instant earliestPlan = null;
            for (Map<String, Object> row : incomplete) {
                missingTotal += ((Number) row.get("missingCount")).intValue();
                Instant plan = ProgressService.toInstantValue(row.get("planTime"));
                if (plan != null && (earliestPlan == null || plan.isBefore(earliestPlan))) {
                    earliestPlan = plan;
                }
            }
            list.add(note("staff-completeness-" + today,
                    "术前资料待补齐 " + incomplete.size() + " 台",
                    "今日待接手术共 " + missingTotal
                            + " 项资料缺失/待确认，打开患者详情查看完整性清单",
                    "mid", dayStart, "资料完整性",
                    String.valueOf(first.get("operId")),
                    session.getString("trueName"), earliestPlan));
        }

        // 待回复咨询留言汇总（只一条；ID 含最新留言 id，新留言到达会重新提醒）
        List<Document> pendingConsults = app.find(new Query(new Criteria().andOperator(
                        Criteria.where("status").is("pending"),
                        Criteria.where("transferStatus").ne("resolved")))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "createdAt"))
                        .limit(50),
                Document.class, "consult_messages");
        if (pendingConsults != null && !pendingConsults.isEmpty()) {
            Document latestConsult = pendingConsults.get(0);
            String latestConsultId = latestConsult.getString("id") != null
                    ? latestConsult.getString("id")
                    : String.valueOf(latestConsult.get("_id"));
            Instant earliestConsult = null;
            for (Document c : pendingConsults) {
                Instant created = ProgressService.toInstantValue(c.getString("createdAt"));
                if (created != null && (earliestConsult == null
                        || created.isBefore(earliestConsult))) {
                    earliestConsult = created;
                }
            }
            long transferredConsults = pendingConsults.stream()
                    .filter(c -> "transferred".equals(c.getString("transferStatus")))
                    .count();
            list.add(note("staff-consult-pending-" + latestConsultId,
                    "咨询留言待回复 " + pendingConsults.size() + " 条"
                            + (transferredConsults > 0
                                    ? "（含已转人工 " + transferredConsults + " 条）" : ""),
                    "患者咨询留言待回复（非急诊通道），打开咨询留言列表回复",
                    "mid",
                    latestConsult.getString("createdAt") != null
                            ? latestConsult.getString("createdAt") : dayStart,
                    "咨询留言", latestConsult.getString("operId"),
                    session.getString("trueName"), earliestConsult));
        }

        // 合并处理状态（认领/转交/已处理）
        List<String> taskIds = new ArrayList<>();
        for (Map<String, Object> m : list) taskIds.add(String.valueOf(m.get("id")));
        Map<String, Document> processed = new LinkedHashMap<>();
        for (Document d : app.find(new Query(Criteria.where("taskId").in(taskIds)),
                Document.class, "staff_task_processes")) {
            if (d.getString("taskId") != null) processed.put(d.getString("taskId"), d);
        }
        int pendingCount = 0;
        Instant now = Instant.now();
        for (Map<String, Object> m : list) {
            Document state = processed.get(String.valueOf(m.get("id")));
            if (state != null) {
                String status = state.getString("status");
                if (status == null) {
                    status = state.getString("processedAt") != null ? "processed" : "pending";
                }
                m.put("status", status);
                m.put("processedBy", state.getString("processedBy"));
                m.put("processedAt", state.getString("processedAt"));
                m.put("claimedBy", state.getString("claimedBy"));
                m.put("claimedAt", state.getString("claimedAt"));
                m.put("transferredFrom", state.getString("transferredFrom"));
                if (state.getString("assignee") != null) {
                    m.put("assignee", state.getString("assignee"));
                }
            }
            boolean done = "processed".equals(m.get("status"));
            if (!done) pendingCount++;
            Instant dueAt = ProgressService.toInstantValue(m.get("dueAt"));
            m.put("overdue", !done && dueAt != null && dueAt.isBefore(now));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("pendingCount", pendingCount);
        return out;
    }

    /**
     * 术后访视列表（S08）：近 7 天已完成/术后手术，
     * 合并 patient_surveys（患者问卷）与 staff_visit_records（访视分配/记录）。
     * pendingCount / surveyPendingCount 为全量口径，不随 status 筛选变化。
     */
    public Map<String, Object> visits(String token, String status) {
        staffService.requireStaff(token);
        String wanted = status == null || status.isBlank() ? "all" : status.trim().toLowerCase();
        if (!List.of("all", "pending", "done").contains(wanted)) {
            throw new IllegalArgumentException("status 仅支持 all/pending/done");
        }
        List<Map<String, Object>> all = visitRows();
        List<Map<String, Object>> list = new ArrayList<>();
        int pendingCount = 0;
        int surveyPendingCount = 0;
        for (Map<String, Object> row : all) {
            if ("pending".equals(row.get("visitStatus"))) pendingCount++;
            if (!Boolean.TRUE.equals(row.get("surveySubmitted"))) surveyPendingCount++;
            if ("all".equals(wanted) || wanted.equals(row.get("visitStatus"))) list.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("pendingCount", pendingCount);
        out.put("surveyPendingCount", surveyPendingCount);
        out.put("scope", "近7天已完成/术后手术（按计划时间，无计划时间按创建时间）");
        return out;
    }

    /** 分配术后访视：默认当前医护，状态置 pending（重新打开）。 */
    public Map<String, Object> assignVisit(String token, String operId, Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        String assignee = body == null || body.get("assignee") == null
                || String.valueOf(body.get("assignee")).isBlank()
                ? session.getString("trueName")
                : String.valueOf(body.get("assignee")).trim();
        String now = Instant.now().toString();
        upsertVisitRecord(canonicalOperId, new Document()
                .append("assignee", assignee)
                .append("status", "pending")
                .append("updatedAt", now));
        auditVisit("staff_visit_assign", canonicalOperId, session, "pending");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("assignee", assignee);
        return out;
    }

    /**
     * 随访批量分配：逐台 upsert staff_visit_records（状态置 pending），
     * 手术不存在/重复 operId 计入 skipped，不中断整批。
     */
    public Map<String, Object> batchAssignVisits(String token, Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        if (body == null || !(body.get("operIds") instanceof List)
                || ((List<?>) body.get("operIds")).isEmpty()) {
            throw new IllegalArgumentException("operIds 至少 1 台");
        }
        List<?> rawIds = (List<?>) body.get("operIds");
        if (rawIds.size() > 100) {
            throw new IllegalArgumentException("单批分配不能超过 100 台");
        }
        String assignee = body.get("assignee") == null
                || String.valueOf(body.get("assignee")).isBlank()
                ? session.getString("trueName")
                : String.valueOf(body.get("assignee")).trim();
        if (assignee != null && assignee.length() > 50) {
            throw new IllegalArgumentException("assignee 不能超过 50 字");
        }
        String now = Instant.now().toString();
        int assigned = 0;
        List<String> skipped = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<String> wanted = new ArrayList<>();
        for (Object raw : rawIds) {
            String operId = raw == null ? null : String.valueOf(raw).trim();
            if (operId != null && !operId.isEmpty() && !wanted.contains(operId)) {
                wanted.add(operId);
            }
        }
        // 手术存在性一次批量查（原逐台 findOperation，每台至多 3 次查询）
        Map<String, Document> found = patientService.findOperations(wanted);
        List<com.mongodb.client.model.WriteModel<Document>> writes =
                new ArrayList<>();
        // 同一台手术以不同 id 形态重复出现也只分配一次（按规范 id 去重）。
        Set<String> seenCanonical = new HashSet<>();
        for (Object raw : rawIds) {
            String operId = raw == null ? null : String.valueOf(raw).trim();
            if (operId == null || operId.isEmpty() || !seen.add(operId)) {
                skipped.add(String.valueOf(raw));
                continue;
            }
            Document op = found.get(operId);
            if (op == null) {
                skipped.add(operId);
                continue;
            }
            String canonicalOperId = ProgressService.idToString(op.get("_id"));
            if (!seenCanonical.add(canonicalOperId)) {
                skipped.add(operId);
                continue;
            }
            writes.add(new com.mongodb.client.model.UpdateOneModel<>(
                    new Document("operId", canonicalOperId),
                    new Document("$set", new Document()
                            .append("assignee", assignee)
                            .append("status", "pending")
                            .append("updatedAt", now))
                            .append("$setOnInsert", new Document(
                                    "_id", UUID.randomUUID().toString())
                                    .append("operId", canonicalOperId)
                                    .append("createdAt", now)),
                    new UpdateOptions().upsert(true)));
            assigned++;
        }
        if (!writes.isEmpty()) {
            try {
                // 无序批量：单台冲突不拖垮整批其余台次。
                app.getCollection("staff_visit_records").bulkWrite(writes,
                        new com.mongodb.client.model.BulkWriteOptions()
                                .ordered(false));
            } catch (RuntimeException e) {
                if (!MongoWrites.isDuplicateKey(e)) throw e;
                // 并发分配同一台时 upsert 输家 duplicate key：逐台重试收敛，
                // 已成功的重复 upsert 幂等无副作用。
                for (com.mongodb.client.model.WriteModel<Document> write : writes) {
                    com.mongodb.client.model.UpdateOneModel<Document> update =
                            (com.mongodb.client.model.UpdateOneModel<Document>) write;
                    MongoWrites.upsert(app.getCollection("staff_visit_records"),
                            (Document) update.getFilter(),
                            (Document) update.getUpdate());
                }
            }
        }
        auditVisit("staff_visit_batch_assign", null, session,
                "assigned=" + assigned + ",skipped=" + skipped.size());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("assignee", assignee);
        out.put("assigned", assigned);
        out.put("skipped", skipped);
        return out;
    }

    /** 记录术后访视：status=done|pending，审计（不记录 note 内容）。 */
    public Map<String, Object> recordVisit(String token, String operId, Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        String status = body == null || body.get("status") == null
                ? "done" : String.valueOf(body.get("status")).trim().toLowerCase();
        if (!"done".equals(status) && !"pending".equals(status)) {
            throw new IllegalArgumentException("status 仅支持 done/pending");
        }
        String note = body == null || body.get("note") == null
                ? null : String.valueOf(body.get("note")).trim();
        if (note != null && note.length() > 1000) {
            throw new IllegalArgumentException("访视记录不能超过 1000 字");
        }
        String now = Instant.now().toString();
        Document fields = new Document()
                .append("note", note)
                .append("status", status)
                .append("visitedBy", session.getString("trueName"))
                .append("updatedAt", now);
        if ("done".equals(status)) fields.append("visitedAt", now);
        upsertVisitRecord(canonicalOperId, fields);
        auditVisit("staff_visit_record", canonicalOperId, session, status);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("visitStatus", status);
        return out;
    }

    private Document requireOperation(String operId) {
        if (operId == null || operId.isBlank()) throw new IllegalArgumentException("缺少 operId");
        Document op = patientService.findOperation(operId.trim());
        if (op == null) throw new ApiException(404, "手术记录不存在");
        return op;
    }

    private void upsertVisitRecord(String operId, Document fields) {
        MongoWrites.upsert(app.getCollection("staff_visit_records"),
                new Document("operId", operId),
                new Document("$set", fields)
                        .append("$setOnInsert", new Document("_id", UUID.randomUUID().toString())
                                .append("operId", operId)
                                .append("createdAt", Instant.now().toString())));
    }

    private void auditVisit(String action, String operId, Document session, String status) {
        app.getCollection("audit_logs").insertOne(new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("action", action)
                .append("operId", operId)
                .append("staffId", session.getString("staffId"))
                .append("staffName", session.getString("trueName"))
                .append("status", status)
                .append("createdAt", Instant.now().toString()));
    }

    /** 近 7 天已完成/术后手术行（访视列表与待办汇总共用）。 */
    private List<Map<String, Object>> visitRows() {
        Instant from = LocalDate.now(ZONE).minusDays(6).atStartOfDay(ZONE).toInstant();
        Map<String, Document> byId = new LinkedHashMap<>();
        for (Document op : ordb.find(new Query(Criteria.where("schedule.planTime")
                        .gte(java.util.Date.from(from)))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "schedule.planTime"))
                        .limit(300),
                Document.class, "operation")) {
            byId.put(ProgressService.idToString(op.get("_id")), op);
        }
        for (Document op : ordb.find(new Query(Criteria.where("createTime")
                        .gte(java.util.Date.from(from)))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "createTime"))
                        .limit(300),
                Document.class, "operation")) {
            byId.putIfAbsent(ProgressService.idToString(op.get("_id")), op);
        }

        List<Document> candidates = new ArrayList<>();
        for (Document op : byId.values()) {
            Instant plan = null;
            Document schedule = op.get("schedule", Document.class);
            if (schedule != null) plan = ProgressService.toInstantValue(schedule.get("planTime"));
            Instant basis = plan != null ? plan : ProgressService.toInstantValue(op.get("createTime"));
            if (basis == null || basis.isBefore(from)) continue;
            candidates.add(op);
        }
        List<Map<String, Object>> timelines = progress.buildTimelines(candidates);
        List<Document> postop = new ArrayList<>();
        Map<String, Map<String, Object>> timelineById = new HashMap<>();
        for (int i = 0; i < candidates.size(); i++) {
            Document op = candidates.get(i);
            Map<String, Object> t = timelines.get(i);
            if (!ProgressService.isPostopPhase(String.valueOf(t.get("phase")))) continue;
            postop.add(op);
            timelineById.put(ProgressService.idToString(op.get("_id")), t);
        }

        List<String> operIds = new ArrayList<>();
        for (Document op : postop) operIds.add(ProgressService.idToString(op.get("_id")));
        Map<String, Document> surveyByOper = new HashMap<>();
        Map<String, Document> recordByOper = new HashMap<>();
        if (!operIds.isEmpty()) {
            for (Document d : app.find(new Query(Criteria.where("operId").in(operIds)),
                    Document.class, "patient_surveys")) {
                String key = d.getString("operId");
                Document prev = surveyByOper.get(key);
                String at = surveyTime(d);
                if (prev == null || (at != null && at.compareTo(
                        surveyTime(prev) == null ? "" : surveyTime(prev)) > 0)) {
                    surveyByOper.put(key, d);
                }
            }
            for (Document d : app.find(new Query(Criteria.where("operId").in(operIds)),
                    Document.class, "staff_visit_records")) {
                if (d.getString("operId") != null) recordByOper.put(d.getString("operId"), d);
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Document op : postop) {
            String operId = ProgressService.idToString(op.get("_id"));
            Map<String, Object> t = timelineById.get(operId);
            Document patient = op.get("patient", Document.class);
            Document applied = op.get("appliedInfo", Document.class);
            Document survey = surveyByOper.get(operId);
            Document record = recordByOper.get(operId);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("operId", operId);
            row.put("patientName", patient == null ? null : patient.getString("name"));
            row.put("age", patient == null ? null : patient.getString("strAge"));
            row.put("sex", patient == null ? null : patient.getString("sex"));
            row.put("surgeryName", applied == null ? null : applied.getString("nishiOper"));
            row.put("roomName", t.get("operRoom"));
            row.put("planTime", t.get("planTime"));
            row.put("phaseLabel", t.get("phaseLabel"));
            row.put("surveySubmitted", survey != null);
            row.put("surveyAt", survey == null ? null : surveyTime(survey));
            row.put("survey", survey == null ? null : surveyView(survey));
            row.put("visitStatus", record != null && "done".equals(record.getString("status"))
                    ? "done" : "pending");
            row.put("assignee", record == null ? null : record.getString("assignee"));
            row.put("visitNote", record == null ? null : record.getString("note"));
            row.put("visitedAt", record == null ? null : record.getString("visitedAt"));
            row.put("visitedBy", record == null ? null : record.getString("visitedBy"));
            rows.add(row);
        }
        rows.sort(Comparator.comparing(
                r -> r.get("planTime") == null ? "" : String.valueOf(r.get("planTime")),
                Comparator.reverseOrder()));
        return rows;
    }

    private String surveyTime(Document d) {
        return d.getString("submittedAt") != null
                ? d.getString("submittedAt") : d.getString("createdAt");
    }

    private Map<String, Object> surveyView(Document d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("pain", d.get("pain") != null ? d.get("pain") : d.get("painScore"));
        m.put("nausea", d.get("nausea"));
        m.put("activity", d.get("activity") != null ? d.get("activity") : d.get("mobility"));
        m.put("sleep", d.get("sleep"));
        m.put("note", d.get("note") != null ? d.get("note") : d.get("comment"));
        return m;
    }

    private Set<String> checkedItems(String operId) {
        return checkedItemsByOper(List.of(operId))
                .getOrDefault(operId, Set.of());
    }

    /** 批量已勾选核查项：一次 $in 查询 + 投影，按 operId 分组。 */
    private Map<String, Set<String>> checkedItemsByOper(List<String> operIds) {
        Map<String, Set<String>> byOper = new HashMap<>();
        if (operIds == null || operIds.isEmpty()) return byOper;
        Query q = new Query(Criteria.where("operId").in(operIds));
        q.fields().include("operId", "item", "checked");
        List<Document> docs = app.find(q, Document.class, "preop_checks");
        if (docs != null) {
            for (Document d : docs) {
                if (Boolean.TRUE.equals(d.getBoolean("checked"))
                        && CHECK_ITEMS.contains(d.getString("item"))
                        && d.getString("operId") != null) {
                    byOper.computeIfAbsent(d.getString("operId"),
                            k -> new HashSet<>()).add(d.getString("item"));
                }
            }
        }
        return byOper;
    }

    /**
     * 摘要草稿生成（S10/A02）：结构化字段确定性模板拼装为 draft，不推断，
     * 字段缺失写「未记录」。可选大模型层仅润色模板草稿为 aiDraft
     * （仅本地/内网模型配置时启用，见 LlmService 数据边界；真实病历
     * 不得发往未经院方批准的外部模型），来源定位保留，须医护审核。
     */
    public Map<String, Object> summaryDraft(String token, String operId) {
        staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String id = ProgressService.idToString(op.get("_id"));
        Document patient = op.get("patient", Document.class);
        Document applied = op.get("appliedInfo", Document.class);
        Document schedule = op.get("schedule", Document.class);
        Map<String, Object> timeline = progress.buildTimeline(op);

        Document mz = docByOperId("mazuiDan", id);
        Map<String, Boolean> docFound = new LinkedHashMap<>();
        docFound.put("麻醉单", mz != null);
        docFound.put("术前单", docByOperId("shuQianDan", id) != null);
        docFound.put("复苏单", docByOperId("fuSuDan", id) != null);
        docFound.put("术后镇痛", docByOperId("shuHouZhenTongPeiFang", id) != null);

        Set<String> doneChecks = checkedItems(id);
        Document survey = latestSurvey(id);

        List<Map<String, Object>> sources = new ArrayList<>();
        String name = val(patient == null ? null : patient.getString("name"));
        String sexAge = joinNonBlank(
                patient == null ? null : patient.getString("sex"),
                patient == null ? null : patient.getString("strAge"));
        String dept = val(applied == null ? null : applied.getString("srcDeptName"));
        String diagnosis = val(applied == null ? null : applied.getString("shuQianZhenDuan"));
        String surgery = val(applied == null ? null : applied.getString("nishiOper"));
        String anesthesia = val(firstNonBlank(
                schedule == null ? null : schedule.getString("mazuiMethod"),
                mz == null ? null : mz.getString("mazuiMethod")));
        String phase = val(String.valueOf(timeline.get("phaseLabel")));
        // 来源值与摘要草稿均为展示文本：按上海时区格式化，勿直出 ISO UTC 原文
        String planTime = val(ProgressService.displayTime(timeline.get("planTime")));
        String room = val(schedule == null ? null : schedule.getString("operRoom"));
        String asa = val(mz == null ? null : mz.getString("asa"));
        String fasting = val(mz == null ? null : mz.getString("shuQianJinShi"));
        String docsText = docFound.entrySet().stream()
                .map(e -> e.getKey() + (e.getValue() ? "已生成" : "未生成"))
                .collect(java.util.stream.Collectors.joining("、"));
        String checksText = doneChecks.size() + "/" + CHECK_ITEMS.size()
                + (doneChecks.isEmpty() ? "" : "（" + String.join("、", doneChecks) + "）");
        String surveyText = survey == null ? "未回收" : surveyText(survey);

        addSource(sources, "患者", "basic", "#basic", name + (sexAge.isBlank() ? "" : "，" + sexAge));
        addSource(sources, "科室", "basic", "#basic", dept);
        addSource(sources, "术前诊断", "basic", "#basic", diagnosis);
        addSource(sources, "拟施手术", "basic", "#basic", surgery);
        addSource(sources, "麻醉方式", "documents/anesthesia", "#documents", anesthesia);
        addSource(sources, "当前阶段", "progress", "#progress", phase);
        addSource(sources, "计划时间", "schedule", "#progress", planTime);
        addSource(sources, "手术间", "schedule", "#progress", room);
        addSource(sources, "ASA", "documents/anesthesia", "#documents", asa);
        addSource(sources, "术前禁食", "documents/anesthesia", "#documents", fasting);
        addSource(sources, "文书", "documents", "#documents", docsText);
        addSource(sources, "术前核查", "checks", "#checks", checksText);
        addSource(sources, "患者问卷（自报）", "survey", "#survey", surveyText);

        String draft = "【摘要草稿，需医护审核】\n"
                + "患者：" + name + (sexAge.isBlank() ? "" : "（" + sexAge + "）")
                + "，科室：" + dept + "。\n"
                + "术前诊断：" + diagnosis + "；拟施手术：" + surgery
                + "；麻醉方式：" + anesthesia + "。\n"
                + "当前阶段：" + phase + "；计划时间：" + planTime
                + "；手术间：" + room + "。\n"
                + "ASA：" + asa + "；术前禁食：" + fasting + "。\n"
                + "文书：" + docsText + "。\n"
                + "术前核查：" + checksText + "。\n"
                + "患者问卷（自报）：" + surveyText + "。";

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operId", id);
        out.put("draft", draft);
        out.put("sources", sources);
        out.put("generatedAt", Instant.now().toString());
        out.put("disclaimer", "草稿需医护审核后使用，不构成医疗结论");
        applyAiDraft(out, draft, llm);
        return out;
    }

    /**
     * A02 模型润色：成功时 aiDraft 带固定审核标注、aiMode=llm；
     * 未启用/失败 aiDraft=null、aiMode=template，不伪造。
     */
    static void applyAiDraft(Map<String, Object> out, String draft, LlmService llm) {
        out.put("aiDraft", null);
        out.put("aiMode", "template");
        if (llm == null || !llm.isEnabled() || draft == null || draft.isBlank()) {
            return;
        }
        String prompt = "你是医护文书助手。仅润色下面摘要草稿的语句使其通顺简洁，"
                + "不得增删或改动任何事实、数字与「未记录」标注，不得推断，"
                + "不得给出诊断、用药、麻醉方案等医疗结论。只输出润色后正文。\n"
                + draft;
        var generated = llm.generate(prompt);
        if (generated.isPresent()) {
            out.put("aiDraft", "【AI 润色草稿，需医护审核】\n" + generated.get());
            out.put("aiMode", "llm");
            out.put("aiModel", llm.model());
        }
    }

    /** 保存编辑后摘要草稿（自有库 staff_summary_drafts，审计不记 content）。 */
    public Map<String, Object> saveSummaryDraft(String token, String operId,
                                                Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String id = ProgressService.idToString(op.get("_id"));
        String content = body == null || body.get("content") == null
                ? null : String.valueOf(body.get("content")).trim();
        if (content == null || content.isEmpty()) {
            throw new IllegalArgumentException("草稿内容不能为空");
        }
        if (content.length() > 4000) {
            throw new IllegalArgumentException("草稿内容不能超过 4000 字");
        }
        String now = Instant.now().toString();
        Document set = new Document()
                .append("content", content)
                .append("savedBy", session.getString("trueName"))
                .append("staffId", session.getString("staffId"))
                .append("savedAt", now)
                .append("status", "draft")
                .append("reviewStatus", null)
                .append("reviewedBy", null)
                .append("reviewedAt", null)
                .append("reviewComment", null);
        // 乐观锁（可选）：客户端带 baseSavedAt 时，仅当草稿未被他人改动才保存，
        // 避免并发编辑后写覆盖先写且审核状态被静默清空。
        Object baseSavedAt = body.get("baseSavedAt");
        if (baseSavedAt != null && !String.valueOf(baseSavedAt).isBlank()) {
            long modified = MongoWrites.modified(
                    app.getCollection("staff_summary_drafts").updateOne(
                            new Document("operId", id).append("savedAt",
                                    String.valueOf(baseSavedAt).trim()),
                            new Document("$set", set)));
            if (modified == 0) {
                throw new IllegalArgumentException(
                        "摘要草稿已被他人修改，请刷新后重试");
            }
        } else {
            MongoWrites.upsert(app.getCollection("staff_summary_drafts"),
                    new Document("operId", id),
                    new Document("$set", set)
                            .append("$setOnInsert",
                                    new Document("_id", UUID.randomUUID().toString())
                                            .append("operId", id)
                                            .append("createdAt", now)));
        }
        app.getCollection("audit_logs").insertOne(new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("action", "staff_summary_draft_save")
                .append("operId", id)
                .append("staffId", session.getString("staffId"))
                .append("staffName", session.getString("trueName"))
                .append("status", "draft")
                .append("createdAt", now));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("operId", id);
        out.put("savedBy", session.getString("trueName"));
        out.put("savedAt", now);
        out.put("status", "draft");
        return out;
    }

    /** 读取已保存摘要草稿；无保存记录返回空字段。 */
    public Map<String, Object> savedSummaryDraft(String token, String operId) {
        staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String id = ProgressService.idToString(op.get("_id"));
        Document d = app.findOne(new Query(Criteria.where("operId").is(id)),
                Document.class, "staff_summary_drafts");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operId", id);
        out.put("content", d == null ? null : d.getString("content"));
        out.put("savedBy", d == null ? null : d.getString("savedBy"));
        out.put("savedAt", d == null ? null : d.getString("savedAt"));
        out.put("status", d == null ? null : d.getString("status"));
        out.put("reviewStatus", d == null ? null : d.getString("reviewStatus"));
        out.put("reviewedBy", d == null ? null : d.getString("reviewedBy"));
        out.put("reviewedAt", d == null ? null : d.getString("reviewedAt"));
        out.put("reviewComment", d == null ? null : d.getString("reviewComment"));
        out.put("disclaimer", "草稿需医护审核后使用，不构成医疗结论");
        return out;
    }

    /**
     * 摘要草稿审核流：approved 通过 / returned 退回修改；
     * 草稿未保存时拒绝审核，审计不记 comment 正文。重新保存会清空审核状态。
     */
    public Map<String, Object> reviewSummaryDraft(String token, String operId,
                                                  Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String id = ProgressService.idToString(op.get("_id"));
        String result = body == null || body.get("result") == null
                ? null : String.valueOf(body.get("result")).trim().toLowerCase();
        if (!"approved".equals(result) && !"returned".equals(result)) {
            throw new IllegalArgumentException("result 仅支持 approved/returned");
        }
        String comment = body == null || body.get("comment") == null
                ? null : String.valueOf(body.get("comment")).trim();
        if (comment != null && comment.length() > 500) {
            throw new IllegalArgumentException("审核意见不能超过 500 字");
        }
        if (comment != null && comment.isEmpty()) comment = null;
        Document d = app.findOne(new Query(Criteria.where("operId").is(id)),
                Document.class, "staff_summary_drafts");
        if (d == null || d.getString("content") == null
                || d.getString("content").isBlank()) {
            throw new IllegalArgumentException("摘要草稿尚未保存，不能审核");
        }
        // 四眼原则：保存人不得审核自己的摘要草稿。
        if (StaffIdentity.samePerson(session.getString("staffId"),
                session.getString("trueName"),
                d.getString("staffId"), d.getString("savedBy"))) {
            throw new com.hospital.surgerymobile.model.ApiException(
                    403, "保存人不能审核自己的摘要草稿");
        }
        // 同一审核结果重复提交幂等返回，不覆盖审核时间、不重复审计。
        if (result.equals(d.getString("reviewStatus"))
                && java.util.Objects.equals(comment, d.getString("reviewComment"))
                && java.util.Objects.equals(session.getString("trueName"),
                        d.getString("reviewedBy"))) {
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("ok", true);
            dup.put("operId", id);
            dup.put("reviewStatus", result);
            dup.put("reviewedBy", d.getString("reviewedBy"));
            dup.put("reviewedAt", d.getString("reviewedAt"));
            dup.put("duplicated", true);
            dup.put("disclaimer", "草稿需医护审核后使用，不构成医疗结论");
            return dup;
        }
        String now = Instant.now().toString();
        // CAS：以读到的 savedAt 为版本，审核期间草稿被重新保存则拒绝，
        // 避免把审核结论落到未看过的新内容上。
        long modified = MongoWrites.modified(
                app.getCollection("staff_summary_drafts").updateOne(
                        new Document("operId", id)
                                .append("savedAt", d.getString("savedAt")),
                        new Document("$set", new Document()
                                .append("reviewStatus", result)
                                .append("reviewedBy", session.getString("trueName"))
                                .append("reviewedAt", now)
                                .append("reviewComment", comment))));
        if (modified == 0) {
            throw new IllegalArgumentException("摘要草稿已更新，请刷新后重新审核");
        }
        app.getCollection("audit_logs").insertOne(new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("action", "staff_summary_draft_review")
                .append("operId", id)
                .append("staffId", session.getString("staffId"))
                .append("staffName", session.getString("trueName"))
                .append("status", result)
                .append("createdAt", now));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("operId", id);
        out.put("reviewStatus", result);
        out.put("reviewedBy", session.getString("trueName"));
        out.put("reviewedAt", now);
        out.put("disclaimer", "草稿需医护审核后使用，不构成医疗结论");
        return out;
    }

    private Document docByOperId(String collection, String operId) {
        if (operId == null || !operId.matches("[0-9a-fA-F]{24}")) return null;
        return ordb.findOne(new Query(Criteria.where("operId").is(operId)),
                Document.class, collection);
    }

    private Document latestSurvey(String operId) {
        Document best = null;
        for (Document d : app.find(new Query(Criteria.where("operId").is(operId)),
                Document.class, "patient_surveys")) {
            String at = surveyTime(d);
            if (best == null || (at != null && at.compareTo(
                    surveyTime(best) == null ? "" : surveyTime(best)) > 0)) {
                best = d;
            }
        }
        return best;
    }

    private String surveyText(Document d) {
        Map<String, Object> v = surveyView(d);
        List<String> parts = new ArrayList<>();
        if (v.get("pain") != null) parts.add("疼痛 " + v.get("pain"));
        if (v.get("nausea") != null) parts.add("恶心 " + v.get("nausea"));
        if (v.get("activity") != null) parts.add("活动 " + v.get("activity"));
        if (v.get("sleep") != null) parts.add("睡眠 " + v.get("sleep"));
        if (v.get("note") != null && !String.valueOf(v.get("note")).isBlank()) {
            parts.add("补充：" + v.get("note"));
        }
        return parts.isEmpty() ? "已回收（无填写内容）" : String.join("，", parts);
    }

    /** 来源定位：locator 为数据出处，target 为详情页可跳转锚点提示。 */
    private void addSource(List<Map<String, Object>> sources, String label,
                           String locator, String target, String value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("value", value);
        m.put("locator", locator);
        m.put("target", target);
        sources.add(m);
    }

    private String val(String s) {
        return s == null || s.isBlank() || "null".equals(s) ? "未记录" : s.trim();
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b;
    }

    private String joinNonBlank(String a, String b) {
        List<String> parts = new ArrayList<>();
        if (a != null && !a.isBlank()) parts.add(a.trim());
        if (b != null && !b.isBlank()) parts.add(b.trim());
        return String.join("，", parts);
    }

    /**
     * 认领待办：状态 processing，责任人=当前医护；已处理不回退。
     * 已被他人认领时拒绝（不再静默抢单），本人重复认领幂等返回首次认领。
     */
    public Map<String, Object> claimNotification(String token, String taskId) {
        Document session = staffService.requireStaff(token);
        String id = requireTaskId(taskId);
        Document existing = taskState(id);
        if (existing != null && isProcessed(existing)) {
            return taskOut(id, "processed", existing);
        }
        if (existing != null && "processing".equals(existing.getString("status"))
                && existing.getString("claimedBy") != null) {
            if (isClaimedByMe(existing, session)) {
                return taskOut(id, "processing", existing);
            }
            throw new IllegalArgumentException("待办已被他人认领");
        }
        String now = Instant.now().toString();
        Document set = new Document()
                .append("status", "processing")
                .append("claimedBy", session.getString("trueName"))
                .append("claimedAt", now)
                .append("assignee", session.getString("trueName"))
                .append("staffId", session.getString("staffId"))
                .append("updatedAt", now);
        // CAS upsert：仅当状态不是 processed/processing 时生效。并发认领/
        // 处理输家 duplicate key 后重试无匹配，回读赢家状态决定返回。
        boolean applied = taskCasUpsert(id,
                new Document("$nin", List.of("processed", "processing")), set, now);
        if (!applied) {
            Document again = taskState(id);
            if (again != null && isProcessed(again)) {
                return taskOut(id, "processed", again);
            }
            if (again != null && isClaimedByMe(again, session)) {
                return taskOut(id, "processing", again);
            }
            throw new IllegalArgumentException("待办已被他人认领");
        }
        auditTask("staff_task_claim", id, session, "processing");
        Map<String, Object> out = taskOut(id, "processing", set);
        out.put("claimedBy", session.getString("trueName"));
        out.put("claimedAt", now);
        out.put("assignee", session.getString("trueName"));
        return out;
    }

    /** 转交待办：责任人改为 toStaff，状态回 pending，记录 transferredFrom。 */
    public Map<String, Object> transferNotification(String token, String taskId,
                                                    Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        String id = requireTaskId(taskId);
        String toStaff = body == null || body.get("toStaff") == null
                ? null : String.valueOf(body.get("toStaff")).trim();
        if (toStaff == null || toStaff.isEmpty()) {
            throw new IllegalArgumentException("缺少接收人 toStaff");
        }
        if (toStaff.length() > 50) {
            throw new IllegalArgumentException("接收人不能超过 50 字");
        }
        Document existing = taskState(id);
        if (existing != null && isProcessed(existing)) {
            throw new IllegalArgumentException("待办已处理，不能转交");
        }
        requireNotClaimedByOther(existing, session);
        // 同一转交重复提交幂等返回，不重复审计。
        if (existing != null && "pending".equals(existing.getString("status"))
                && toStaff.equals(existing.getString("assignee"))
                && java.util.Objects.equals(session.getString("trueName"),
                        existing.getString("transferredFrom"))) {
            Map<String, Object> dup = taskOut(id, "pending", existing);
            dup.put("duplicated", true);
            return dup;
        }
        String now = Instant.now().toString();
        Document set = new Document()
                .append("status", "pending")
                .append("assignee", toStaff)
                .append("transferredFrom", session.getString("trueName"))
                .append("transferredAt", now)
                .append("claimedBy", null)
                .append("claimedAt", null)
                .append("staffId", session.getString("staffId"))
                .append("updatedAt", now);
        // CAS upsert：已处理待办不能被并发转交打回 pending。
        boolean applied = taskCasUpsert(id,
                new Document("$ne", "processed"), set, now);
        if (!applied) {
            Document again = taskState(id);
            if (again != null && isProcessed(again)) {
                throw new IllegalArgumentException("待办已处理，不能转交");
            }
            throw new IllegalArgumentException("待办状态已变化，请刷新后重试");
        }
        auditTask("staff_task_transfer", id, session, "pending");
        Map<String, Object> out = taskOut(id, "pending", set);
        out.put("assignee", toStaff);
        out.put("transferredFrom", session.getString("trueName"));
        return out;
    }

    /** 处理待办：taskId 唯一，幂等；认领后处理保留 claimedBy。 */
    public Map<String, Object> processNotification(String token, String taskId,
                                                   Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        String id = requireTaskId(taskId);
        Document existing = taskState(id);
        if (existing != null && isProcessed(existing)) {
            return taskOut(id, "processed", existing);
        }
        requireNotClaimedByOther(existing, session);
        String noteText = body == null || body.get("note") == null
                ? null : String.valueOf(body.get("note")).trim();
        if (noteText != null && noteText.length() > 500) {
            throw new IllegalArgumentException("处理备注不能超过 500 字");
        }
        String now = Instant.now().toString();
        Document set = new Document()
                .append("status", "processed")
                .append("processedBy", session.getString("trueName"))
                .append("staffId", session.getString("staffId"))
                .append("processedAt", now)
                .append("updatedAt", now);
        if (noteText != null && !noteText.isEmpty()) set.append("note", noteText);
        // CAS upsert：并发处理只有一方生效并写审计，输家回读首次处理结果。
        boolean applied = taskCasUpsert(id,
                new Document("$ne", "processed"), set, now);
        if (!applied) {
            Document again = taskState(id);
            if (again != null && isProcessed(again)) {
                return taskOut(id, "processed", again);
            }
            throw new IllegalArgumentException("待办状态已变化，请刷新后重试");
        }
        auditTask("staff_task_process", id, session, "processed");
        Map<String, Object> out = taskOut(id, "processed", set);
        out.put("processedBy", session.getString("trueName"));
        out.put("processedAt", now);
        return out;
    }

    /**
     * 待办状态 CAS upsert：filter 带状态条件，唯一索引 taskId 下并发输家
     * duplicate key 后由 MongoWrites 重试普通 update；无匹配返回 false，
     * 调用方回读当前状态决定幂等返回或冲突报错。
     */
    private boolean taskCasUpsert(String id, Document statusCondition,
                                  Document set, String now) {
        com.mongodb.client.result.UpdateResult result = MongoWrites.upsert(
                app.getCollection("staff_task_processes"),
                new Document("taskId", id).append("status", statusCondition),
                new Document("$set", set)
                        .append("$setOnInsert", new Document("_id", UUID.randomUUID().toString())
                                .append("taskId", id)
                                .append("createdAt", now)));
        return MongoWrites.matched(result) > 0 || MongoWrites.upserted(result);
    }

    /**
     * 人员字段姓名匹配：精确相等，或姓名+职称后缀（张三医生/张三主任）。
     * 不做任意子串匹配，避免短名命中他人全名（张三 命中 张三丰）。
     */
    static boolean nameMatchesPersonnel(String name, String value) {
        if (name == null || value == null) return false;
        String v = value.trim();
        if (v.equals(name)) return true;
        if (!v.startsWith(name)) return false;
        String suffix = v.substring(name.length()).trim();
        return List.of("医生", "主任", "副主任", "护士长", "护士",
                "教授", "副教授", "主治医师", "住院医师", "医师").contains(suffix);
    }

    private boolean isClaimedByMe(Document state, Document session) {
        return StaffIdentity.samePerson(session.getString("staffId"),
                session.getString("trueName"),
                state.getString("staffId"), state.getString("claimedBy"));
    }

    /** 已被他人认领（processing 且认领人不是我）时禁止处理/转交。 */
    private void requireNotClaimedByOther(Document existing, Document session) {
        if (existing != null
                && "processing".equals(existing.getString("status"))
                && existing.getString("claimedBy") != null
                && !isClaimedByMe(existing, session)) {
            throw new ApiException(403, "待办已被他人认领，不能处理或转交");
        }
    }

    /**
     * 待办 id 白名单：只接受 notifications() 确定性生成的 id 形态，
     * 防止任意 id 预处理/预认领未来待办（如提前把明日核查待办标已处理
     * 使其不再提醒）。日期型 id 不得为未来日期。
     */
    static boolean isKnownTaskId(String id, java.time.LocalDate today) {
        if (id == null) return false;
        java.util.regex.Matcher dated = java.util.regex.Pattern.compile(
                "^staff-(urgent|pending|visit-pending|completeness)"
                        + "-(\\d{4}-\\d{2}-\\d{2})$").matcher(id);
        if (dated.matches()) {
            try {
                return !java.time.LocalDate.parse(dated.group(2)).isAfter(today);
            } catch (Exception e) {
                return false;
            }
        }
        return id.matches("^staff-check-[A-Za-z0-9_-]{1,64}$")
                || id.matches("^staff-(handover|consult)-pending-[A-Za-z0-9_-]{1,64}$");
    }

    private String requireTaskId(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("缺少待办 id");
        }
        String id = taskId.trim();
        if (!isKnownTaskId(id, java.time.LocalDate.now(ZONE))) {
            throw new IllegalArgumentException("待办 id 不合法");
        }
        return id;
    }

    private Document taskState(String taskId) {
        return app.findOne(new Query(Criteria.where("taskId").is(taskId)),
                Document.class, "staff_task_processes");
    }

    private boolean isProcessed(Document state) {
        return "processed".equals(state.getString("status"))
                || (state.getString("status") == null
                && state.getString("processedAt") != null);
    }

    private Map<String, Object> taskOut(String taskId, String status, Document state) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("id", taskId);
        out.put("status", status);
        out.put("assignee", state == null ? null : state.getString("assignee"));
        out.put("claimedBy", state == null ? null : state.getString("claimedBy"));
        out.put("claimedAt", state == null ? null : state.getString("claimedAt"));
        out.put("transferredFrom", state == null ? null : state.getString("transferredFrom"));
        out.put("processedBy", state == null ? null : state.getString("processedBy"));
        out.put("processedAt", state == null ? null : state.getString("processedAt"));
        return out;
    }

    private void auditTask(String action, String taskId, Document session, String status) {
        app.getCollection("audit_logs").insertOne(new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("action", action)
                .append("taskId", taskId)
                .append("staffId", session.getString("staffId"))
                .append("staffName", session.getString("trueName"))
                .append("status", status)
                .append("createdAt", Instant.now().toString()));
    }

    // ---------- 术前资料完整性 ----------

    /**
     * 术前资料完整性：手术安排/诊断/麻醉方式/ASA/禁食/四类文书/核查/
     * 患者准备确认/术前问卷。缺失标 missing、无法判定标 unknown，不推断。
     */
    public Map<String, Object> completeness(String token, String operId) {
        staffService.requireStaff(token);
        Document op = requireOperation(operId);
        String id = ProgressService.idToString(op.get("_id"));
        Document schedule = op.get("schedule", Document.class);
        Document applied = op.get("appliedInfo", Document.class);
        Map<String, Document> docs = new LinkedHashMap<>();
        docs.put("mazuiDan", docByOperId("mazuiDan", id));
        docs.put("shuQianDan", docByOperId("shuQianDan", id));
        docs.put("fuSuDan", docByOperId("fuSuDan", id));
        docs.put("shuHouZhenTongPeiFang", docByOperId("shuHouZhenTongPeiFang", id));
        List<Map<String, Object>> items = completenessItems(
                schedule == null ? null : schedule.get("planTime"),
                schedule == null ? null : schedule.getString("operRoom"),
                applied == null ? null : applied.getString("shuQianZhenDuan"),
                schedule == null ? null : schedule.getString("mazuiMethod"),
                id, docs, checkedItems(id).size(),
                existsInApp("prep_acknowledgements", id),
                latestQuestionnaireStatus(id));
        return completenessOut(id, items);
    }

    /** 今日待接（未完成/未取消）手术中资料不完整的台次（批量查询）。 */
    private List<Map<String, Object>> incompleteToday(
            List<Map<String, Object>> rows,
            Map<String, Set<String>> preloadedChecks) {
        List<Map<String, Object>> pendingRows = new ArrayList<>();
        List<String> operIds = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String phase = String.valueOf(r.get("phaseLabel"));
            if ("已完成".equals(phase) || "已取消".equals(phase)) continue;
            if (r.get("operId") == null) continue;
            pendingRows.add(r);
            operIds.add(String.valueOf(r.get("operId")));
        }
        if (operIds.isEmpty()) return List.of();

        Map<String, Map<String, Document>> docsByOper = new HashMap<>();
        for (String coll : List.of("mazuiDan", "shuQianDan", "fuSuDan",
                "shuHouZhenTongPeiFang")) {
            List<Document> docs = ordb.find(new Query(Criteria.where("operId").in(operIds)),
                    Document.class, coll);
            if (docs == null) continue;
            for (Document d : docs) {
                docsByOper.computeIfAbsent(d.getString("operId"),
                        k -> new LinkedHashMap<>()).put(coll, d);
            }
        }
        Map<String, Set<String>> checksByOper = preloadedChecks == null
                ? checkedItemsByOper(operIds) : preloadedChecks;
        Set<String> acked = operIdsInApp("prep_acknowledgements", operIds);
        Map<String, String> questionnaireByOper = new HashMap<>();
        List<Document> questionnaires = app.find(
                new Query(Criteria.where("operId").in(operIds)),
                Document.class, "preop_questionnaires");
        if (questionnaires != null) {
            for (Document d : questionnaires) {
                questionnaireByOper.put(d.getString("operId"),
                        d.getString("reviewStatus") != null
                                ? d.getString("reviewStatus") : "pending");
            }
        }

        List<Map<String, Object>> incomplete = new ArrayList<>();
        for (Map<String, Object> r : pendingRows) {
            String operId = String.valueOf(r.get("operId"));
            List<Map<String, Object>> items = completenessItems(
                    r.get("planTime"),
                    r.get("operRoom") == null ? null : String.valueOf(r.get("operRoom")),
                    r.get("shuQianZhenDuan") == null
                            ? null : String.valueOf(r.get("shuQianZhenDuan")),
                    r.get("mazuiMethod") == null ? null : String.valueOf(r.get("mazuiMethod")),
                    operId,
                    docsByOper.getOrDefault(operId, Map.of()),
                    checksByOper.getOrDefault(operId, Set.of()).size(),
                    acked.contains(operId),
                    questionnaireByOper.get(operId));
            long missingCount = items.stream()
                    .filter(i -> !"ok".equals(i.get("status"))).count();
            if (missingCount > 0) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("operId", operId);
                row.put("planTime", r.get("planTime"));
                row.put("missingCount", (int) missingCount);
                incomplete.add(row);
            }
        }
        return incomplete;
    }

    static List<Map<String, Object>> completenessItems(
            Object planTime, String operRoom, String diagnosis, String scheduleAnesthesia,
            String operId, Map<String, Document> docs, int checkDone,
            boolean prepAcked, String questionnaireStatus) {
        Document mz = docs == null ? null : docs.get("mazuiDan");
        boolean hexId = operId != null && operId.matches("[0-9a-fA-F]{24}");
        int docCount = 0;
        if (docs != null) {
            for (String coll : List.of("mazuiDan", "shuQianDan", "fuSuDan",
                    "shuHouZhenTongPeiFang")) {
                if (docs.get(coll) != null) docCount++;
            }
        }
        String anesthesia = firstNonBlank(scheduleAnesthesia,
                mz == null ? null : mz.getString("mazuiMethod"));
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(completenessItem("schedule", "手术安排",
                planTime != null && operRoom != null && !operRoom.isBlank() ? "ok" : "missing",
                planTime == null ? "未排计划时间"
                        : operRoom == null || operRoom.isBlank() ? "未排手术间" : "已排班"));
        items.add(completenessItem("diagnosis", "诊断",
                nonBlank(diagnosis) ? "ok" : "missing",
                nonBlank(diagnosis) ? "已记录" : "未记录术前诊断"));
        items.add(completenessItem("anesthesia", "麻醉方式",
                nonBlank(anesthesia) ? "ok" : "missing",
                nonBlank(anesthesia) ? anesthesia : "未记录麻醉方式"));
        items.add(completenessItem("asa", "ASA",
                mz == null ? "unknown"
                        : nonBlank(mz.getString("asa")) ? "ok" : "missing",
                mz == null ? "麻醉单未生成，无法判定"
                        : nonBlank(mz.getString("asa")) ? mz.getString("asa") : "麻醉单未填 ASA"));
        items.add(completenessItem("fasting", "禁食信息",
                mz == null ? "unknown"
                        : nonBlank(mz.getString("shuQianJinShi")) ? "ok" : "missing",
                mz == null ? "麻醉单未生成，无法判定"
                        : nonBlank(mz.getString("shuQianJinShi"))
                        ? mz.getString("shuQianJinShi") : "麻醉单未填禁食信息"));
        items.add(completenessItem("documents", "四类文书",
                !hexId ? "unknown" : docCount == 4 ? "ok" : "missing",
                !hexId ? "手术标识异常，无法判定" : "已生成 " + docCount + "/4"));
        items.add(completenessItem("checks", "术前核查",
                checkDone >= CHECK_ITEMS.size() ? "ok" : "missing",
                "已确认 " + Math.min(checkDone, CHECK_ITEMS.size())
                        + "/" + CHECK_ITEMS.size() + " 项"));
        items.add(completenessItem("prepAck", "患者准备确认",
                prepAcked ? "ok" : "missing",
                prepAcked ? "患者已阅读确认" : "患者尚未确认"));
        items.add(completenessItem("questionnaire", "术前问卷提交",
                questionnaireStatus != null ? "ok" : "missing",
                questionnaireStatus == null ? "患者尚未提交"
                        : "已提交，审核状态 " + questionnaireStatus));
        return items;
    }

    private static Map<String, Object> completenessItem(String key, String label,
                                                        String status, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("status", status);
        m.put("detail", detail);
        // A05：区分未知（无法判定）与不适用，并给出原始记录定位
        m.put("applicability", "unknown".equals(status) ? "unknown"
                : "not_applicable".equals(status) ? "not_applicable" : "applicable");
        String[] loc = switch (key) {
            case "schedule" -> new String[]{"schedule", "#schedule", "operation.schedule"};
            case "diagnosis" -> new String[]{"basic", "#basic", "operation.appliedInfo"};
            case "anesthesia", "asa", "fasting" ->
                    new String[]{"documents/anesthesia", "#documents", "mazuiDan"};
            case "documents" -> new String[]{"documents", "#documents",
                    "mazuiDan/shuQianDan/fuSuDan/shuHouZhenTongPeiFang"};
            case "checks" -> new String[]{"checks", "#checks", "preop_checks（本系统）"};
            case "prepAck" -> new String[]{"prep", "#prep", "prep_acknowledgements（本系统）"};
            case "questionnaire" -> new String[]{"survey", "#survey",
                    "preop_questionnaires（患者自报）"};
            default -> new String[]{"basic", "#basic", "operation"};
        };
        m.put("locator", loc[0]);
        m.put("target", loc[1]);
        m.put("source", loc[2]);
        return m;
    }

    private static boolean nonBlank(String s) {
        return s != null && !s.isBlank();
    }

    static Map<String, Object> completenessOut(String operId,
                                               List<Map<String, Object>> items) {
        int okCount = 0;
        List<String> missing = new ArrayList<>();
        List<String> missingItems = new ArrayList<>();
        List<String> unknownItems = new ArrayList<>();
        List<String> notApplicableItems = new ArrayList<>();
        for (Map<String, Object> item : items) {
            String label = String.valueOf(item.get("label"));
            switch (String.valueOf(item.get("status"))) {
                case "ok" -> okCount++;
                case "missing" -> { missing.add(label); missingItems.add(label); }
                case "unknown" -> { missing.add(label); unknownItems.add(label); }
                case "not_applicable" -> notApplicableItems.add(label);
                default -> missing.add(label);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operId", operId);
        out.put("items", items);
        out.put("okCount", okCount);
        out.put("total", items.size());
        out.put("missing", missing);
        out.put("missingItems", missingItems);
        out.put("unknownItems", unknownItems);
        out.put("notApplicableItems", notApplicableItems);
        out.put("note", "完整性按现有记录判定，缺失不推断临床结论");
        return out;
    }

    private boolean existsInApp(String collection, String operId) {
        return app.findOne(new Query(Criteria.where("operId").is(operId)),
                Document.class, collection) != null;
    }

    private Set<String> operIdsInApp(String collection, List<String> operIds) {
        Set<String> found = new HashSet<>();
        List<Document> docs = app.find(new Query(Criteria.where("operId").in(operIds)),
                Document.class, collection);
        if (docs != null) {
            for (Document d : docs) {
                if (d.getString("operId") != null) found.add(d.getString("operId"));
            }
        }
        return found;
    }

    private String latestQuestionnaireStatus(String operId) {
        List<Document> docs = app.find(new Query(Criteria.where("operId").is(operId))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "submittedAt"))
                        .limit(1),
                Document.class, "preop_questionnaires");
        if (docs == null || docs.isEmpty()) return null;
        String status = docs.get(0).getString("reviewStatus");
        return status != null ? status : "pending";
    }

    private Map<String, Object> note(String id, String title, String body, String level,
                                     String time, String source, String operId, String assignee) {
        return note(id, title, body, level, time, source, operId, assignee, null);
    }

    private Map<String, Object> note(String id, String title, String body, String level,
                                     String time, String source, String operId, String assignee,
                                     Instant dueBasis) {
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
        m.put("claimedBy", null);
        m.put("claimedAt", null);
        m.put("transferredFrom", null);
        Instant basis = dueBasis != null ? dueBasis : ProgressService.toInstantValue(time);
        Instant dueAt = dueAtFor(source, basis);
        m.put("dueAt", dueAt == null ? null : dueAt.toString());
        m.put("dueRule", dueRuleFor(source));
        m.put("overdue", false);
        return m;
    }

    /**
     * 待办截止规则（应用规则，待院方确认）：
     * 急诊=生成+2h，核查/资料完整性=手术计划时间，访视=计划+3天，
     * 交接=创建+12h，其他=生成+24h。basis 为各来源的生成/计划/创建基准时间。
     */
    static Instant dueAtFor(String source, Instant basis) {
        if (basis == null) return null;
        if (source == null) return basis.plusSeconds(24 * 3600);
        switch (source) {
            case "急诊":
                return basis.plusSeconds(2 * 3600);
            case "术前核查":
            case "资料完整性":
                return basis;
            case "术后访视":
                return basis.plusSeconds(3 * 24 * 3600);
            case "交接班":
                return basis.plusSeconds(12 * 3600);
            default:
                return basis.plusSeconds(24 * 3600);
        }
    }

    static String dueRuleFor(String source) {
        if (source == null) return "生成后 24 小时内处理";
        switch (source) {
            case "急诊":
                return "急诊待办生成后 2 小时内处理";
            case "术前核查":
                return "手术计划时间前完成核查";
            case "资料完整性":
                return "手术计划时间前补齐资料";
            case "术后访视":
                return "计划手术时间后 3 天内完成访视";
            case "交接班":
                return "交接创建后 12 小时内确认";
            default:
                return "生成后 24 小时内处理";
        }
    }

    private Map<String, Object> rowOf(Document op, Object phaseLabel) {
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
        row.put("phaseLabel", phaseLabel);
        return row;
    }
}
