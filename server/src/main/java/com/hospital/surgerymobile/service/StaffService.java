package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.LoginRequest;
import com.hospital.surgerymobile.security.HandAnesPassword;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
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
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 医护端：登录（复用手麻 MD5 口令）、排班、患者卡片、文书、质控。 */
@Service
public class StaffService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final MongoTemplate ordb;
    private final MongoTemplate app;
    private final ProgressService progress;
    private final PatientService patientService;
    private final String demoPassword;

    public StaffService(MongoTemplate ordbTemplate, MongoTemplate appTemplate,
                        ProgressService progress, PatientService patientService,
                        @Value("${surgery.staff-demo-password}") String demoPassword) {
        this.ordb = ordbTemplate;
        this.app = appTemplate;
        this.progress = progress;
        this.patientService = patientService;
        this.demoPassword = demoPassword;
    }

    /**
     * 登录校验顺序：
     * 1) 手麻 account.pwd = MD5(明文) 大写 hex（正式复用）
     * 2) 演示密码（application.yml，便于本地联调；生产应关闭或改为空）
     */
    public Map<String, Object> login(LoginRequest req) {
        if (req.getLoginName() == null || req.getLoginName().trim().isEmpty()) {
            throw new IllegalArgumentException("请输入工号/登录名");
        }
        String key = req.getLoginName().trim();
        Document account = ordb.findOne(
                new Query(new Criteria().orOperator(
                        Criteria.where("loginName").is(key),
                        Criteria.where("workID").is(key),
                        Criteria.where("trueName").is(key)
                )),
                Document.class,
                "account");
        if (account == null || !Boolean.TRUE.equals(account.getBoolean("canLogin"))) {
            throw new IllegalArgumentException("账号不存在或不可登录");
        }

        String raw = req.getPassword() == null ? "" : req.getPassword();
        String stored = account.getString("pwd");
        boolean ok = HandAnesPassword.matches(raw, stored);
        if (!ok && demoPassword != null && !demoPassword.isEmpty()
                && demoPassword.equals(raw)) {
            ok = true; // 本地演示通道
        }
        if (!ok) {
            throw new IllegalArgumentException("密码错误（与手麻系统同一套口令）");
        }

        String token = UUID.randomUUID().toString().replace("-", "");
        String staffId = account.getString("loginName");
        Document session = new Document()
                .append("token", token)
                .append("staffId", staffId)
                .append("trueName", account.getString("trueName"))
                .append("role", account.getString("role"))
                .append("officeName", account.getString("officeName"))
                .append("createdAt", Instant.now().toString());
        app.getCollection("staff_sessions").deleteMany(new Document("staffId", staffId));
        app.getCollection("staff_sessions").insertOne(session);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", token);
        out.put("user", user(account));
        return out;
    }

    public Document requireStaff(String token) {
        if (token == null || token.trim().isEmpty()) throw new SecurityException("未登录");
        Document s = app.findOne(
                new Query(Criteria.where("token").is(token)),
                Document.class,
                "staff_sessions");
        if (s == null) throw new SecurityException("登录已失效");
        return s;
    }

    private Map<String, Object> user(Document account) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("loginName", account.getString("loginName"));
        m.put("trueName", account.getString("trueName"));
        m.put("role", account.getString("role"));
        m.put("officeName", account.getString("officeName"));
        m.put("title", account.getString("title"));
        return m;
    }

    /** 当日（或指定日期）手术排班。 */
    public Map<String, Object> schedule(String token, String dateStr) {
        requireStaff(token);
        LocalDate date = (dateStr == null || dateStr.trim().isEmpty())
                ? LocalDate.now(ZONE) : LocalDate.parse(dateStr.trim());
        Instant start = date.atStartOfDay(ZONE).toInstant();
        Instant end = date.plusDays(1).atStartOfDay(ZONE).toInstant();

        List<Document> ops = ordb.find(
                new Query(Criteria.where("schedule.planTime")
                        .gte(java.util.Date.from(start))
                        .lt(java.util.Date.from(end))),
                Document.class,
                "operation");

        List<Map<String, Object>> list = new ArrayList<>();
        for (Document op : ops) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("operId", ProgressService.idToString(op.get("_id")));
            Document schedule = op.get("schedule", Document.class);
            Document patient = op.get("patient", Document.class);
            Document applied = op.get("appliedInfo", Document.class);
            if (schedule != null) {
                row.put("planTime", schedule.get("planTime"));
                row.put("operRoom", schedule.getString("operRoom"));
                row.put("operIndex", schedule.getString("operIndex"));
                row.put("scheduleFlag", schedule.getString("flag"));
                row.put("mazuiMethod", schedule.getString("mazuiMethod"));
            }
            if (patient != null) {
                row.put("name", patient.getString("name"));
                row.put("sex", patient.getString("sex"));
                row.put("strAge", patient.getString("strAge"));
            }
            if (applied != null) {
                row.put("urgent", "urgent".equals(applied.getString("type")));
                row.put("operName", applied.getString("nishiOper"));
                row.put("srcDeptName", applied.getString("srcDeptName"));
                row.put("shuQianZhenDuan", applied.getString("shuQianZhenDuan"));
            }
            row.put("phaseLabel", progress.buildTimeline(op).get("phaseLabel"));
            list.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date.toString());
        out.put("list", list);
        out.put("total", list.size());
        return out;
    }

    /** 患者卡片列表：关键词可选。 */
    public Map<String, Object> patients(String token, String keyword) {
        requireStaff(token);
        Query query = new Query();
        if (keyword != null && !keyword.trim().isEmpty()) {
            String k = keyword.trim();
            query.addCriteria(new Criteria().orOperator(
                    Criteria.where("patient.name").regex(java.util.regex.Pattern.quote(k), "i"),
                    Criteria.where("visitID").is(k),
                    Criteria.where("patientID").is(k)
            ));
        }
        query.with(org.springframework.data.domain.Sort.by(
                        org.springframework.data.domain.Sort.Direction.DESC, "createTime"))
                .limit(50);

        List<Document> ops = ordb.find(query, Document.class, "operation");
        List<Map<String, Object>> list = new ArrayList<>();
        for (Document op : ops) {
            Map<String, Object> row = new LinkedHashMap<>();
            String operId = ProgressService.idToString(op.get("_id"));
            row.put("operId", operId);
            Document patient = op.get("patient", Document.class);
            Document applied = op.get("appliedInfo", Document.class);
            if (patient != null) {
                row.put("name", patient.getString("name"));
                row.put("sex", patient.getString("sex"));
                row.put("strAge", patient.getString("strAge"));
                row.put("BMI", patient.getString("BMI"));
            }
            row.put("visitID", op.getString("visitID"));
            if (applied != null) {
                row.put("operName", applied.getString("nishiOper"));
                row.put("shuQianZhenDuan", applied.getString("shuQianZhenDuan"));
                row.put("urgent", "urgent".equals(applied.getString("type")));
                row.put("srcDeptName", applied.getString("srcDeptName"));
            }
            Document schedule = op.get("schedule", Document.class);
            if (schedule != null) {
                row.put("planTime", schedule.get("planTime"));
                row.put("operRoom", schedule.getString("operRoom"));
            }
            if (operId != null && operId.matches("[0-9a-fA-F]{24}")) {
                Document mz = ordb.findOne(
                        new Query(Criteria.where("operId").is(operId)),
                        Document.class,
                        "mazuiDan");
                if (mz != null) {
                    row.put("asa", mz.getString("asa"));
                    row.put("mazuiMethod", mz.getString("mazuiMethod"));
                }
            }
            row.put("phaseLabel", progress.buildTimeline(op).get("phaseLabel"));
            list.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", list.size());
        return out;
    }

    public Map<String, Object> patientDetail(String token, String operId) {
        requireStaff(token);
        Document op = patientService.findOperation(operId);
        if (op == null) throw new IllegalArgumentException("手术记录不存在");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operId", ProgressService.idToString(op.get("_id")));
        out.put("patient", patientService.profile(op));

        Document applied = op.get("appliedInfo", Document.class);
        if (applied != null) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("type", applied.getString("type"));
            a.put("operLevel", applied.getString("operLevel"));
            a.put("shuQianZhenDuan", applied.getString("shuQianZhenDuan"));
            a.put("nishiOper", applied.getString("nishiOper"));
            a.put("mazuiMethodHis", applied.getString("mazuiMethodHis"));
            a.put("applyDoctorName", applied.getString("applyDoctorName"));
            a.put("srcDeptName", applied.getString("srcDeptName"));
            out.put("applied", a);
        }
        Document schedule = op.get("schedule", Document.class);
        if (schedule != null) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("planTime", schedule.get("planTime"));
            s.put("operRoom", schedule.getString("operRoom"));
            s.put("operIndex", schedule.getString("operIndex"));
            s.put("flag", schedule.getString("flag"));
            s.put("mazuiMethod", schedule.getString("mazuiMethod"));
            out.put("schedule", s);
        }
        out.put("timeline", progress.buildTimeline(op));

        String id = ProgressService.idToString(op.get("_id"));
        if (id != null && id.matches("[0-9a-fA-F]{24}")) {
            Document mz = ordb.findOne(
                    new Query(Criteria.where("operId").is(id)),
                    Document.class,
                    "mazuiDan");
            if (mz != null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("asa", mz.getString("asa"));
                m.put("mazuiMethod", mz.getString("mazuiMethod"));
                m.put("bodyPosition", mz.getString("bodyPosition"));
                m.put("shuQianJinShi", mz.getString("shuQianJinShi"));
                m.put("mazuiXiaoGuo", mz.getString("mazuiXiaoGuo"));
                m.put("shuhouzhenduan", mz.getString("shuhouzhenduan"));
                m.put("yishishoushu", mz.getString("yishishoushu"));
                out.put("mazuiSummary", m);
            }
        }
        return out;
    }

    /** 文书只读：mazuiDan / shuQianDan / fuSuDan / shuHouZhenTongPeiFang。 */
    public Map<String, Object> document(String token, String operId, String type) {
        requireStaff(token);
        String coll;
        if ("mazuiDan".equals(type)) {
            coll = "mazuiDan";
        } else if ("shuQianDan".equals(type)) {
            coll = "shuQianDan";
        } else if ("fuSuDan".equals(type)) {
            coll = "fuSuDan";
        } else if ("shuHouZhenTongPeiFang".equals(type)) {
            coll = "shuHouZhenTongPeiFang";
        } else {
            throw new IllegalArgumentException("不支持的文书类型");
        }
        if (operId == null || !operId.matches("[0-9a-fA-F]{24}")) {
            throw new IllegalArgumentException("operId 无效");
        }
        Document doc = ordb.findOne(
                new Query(Criteria.where("operId").is(operId)),
                Document.class,
                coll);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.put("operId", operId);
        out.put("found", doc != null);
        out.put("data", doc);
        return out;
    }

    /**
     * 质控深化（S09）：周期指标 + 保留旧全量字段兼容。
     * 周期口径：以计划手术时间 schedule.planTime 落入周期为准，
     * 无计划时间以 createTime 兜底；比率为百分比，分母为 0 时 rate=null。
     */
    public Map<String, Object> stats(String token, Integer daysParam) {
        requireStaff(token);
        int days = daysParam == null ? 14 : daysParam;
        if (days != 7 && days != 14 && days != 30) {
            throw new IllegalArgumentException("days 仅支持 7/14/30");
        }
        LocalDate today = LocalDate.now(ZONE);
        LocalDate fromDate = today.minusDays(days - 1L);
        Instant from = fromDate.atStartOfDay(ZONE).toInstant();
        Instant to = today.plusDays(1).atStartOfDay(ZONE).toInstant();

        Map<String, Object> out = new LinkedHashMap<>();
        // 旧字段：全量累计，保留兼容
        long operationTotal = ordb.count(new Query(), "operation");
        long mazuiDanTotal = ordb.count(new Query(), "mazuiDan");
        long urgentCountAll = ordb.count(
                new Query(Criteria.where("appliedInfo.type").is("urgent")), "operation");
        out.put("operationTotal", operationTotal);
        out.put("mazuiDanTotal", mazuiDanTotal);
        out.put("urgentCount", urgentCountAll);
        out.put("urgentRate", rate(urgentCountAll, operationTotal));
        out.put("urgentRateDenominator", operationTotal);
        out.put("documentRate", rate(mazuiDanTotal, operationTotal));
        out.put("documentRateDenominator", operationTotal);
        out.put("documentRateNote", "麻醉单总数 / 手术总数（全量累计，非完成率口径，待院方确认）");
        out.put("todaySchedule", ordb.count(new Query(Criteria.where("schedule.planTime")
                .gte(java.util.Date.from(today.atStartOfDay(ZONE).toInstant()))
                .lt(java.util.Date.from(today.plusDays(1).atStartOfDay(ZONE).toInstant()))),
                "operation"));

        // 周期手术：计划时间优先、无则创建时间兜底（与术后访视口径一致）
        List<Document> periodOps = periodOperations(from, to);
        List<String> operIds = new ArrayList<>();
        List<String> postopIds = new ArrayList<>();
        long urgent = 0;
        long cancelled = 0;
        Map<String, Long> deptCounts = new HashMap<>();
        for (Document op : periodOps) {
            String operId = ProgressService.idToString(op.get("_id"));
            if (operId != null) operIds.add(operId);
            Document applied = op.get("appliedInfo", Document.class);
            Document schedule = op.get("schedule", Document.class);
            if (applied != null && "urgent".equals(applied.getString("type"))) urgent++;
            if (schedule != null && "已取消".equals(schedule.getString("flag"))) cancelled++;
            String dept = applied == null ? null : applied.getString("srcDeptName");
            deptCounts.merge(dept == null || dept.isBlank() ? "未记录科室" : dept,
                    1L, Long::sum);
            if (operId != null && ProgressService.isPostopPhase(phaseOf(op))) {
                postopIds.add(operId);
            }
        }
        long periodTotal = periodOps.size();
        long postopTotal = postopIds.size();

        long mazuiDone = countDistinctOperIds("mazuiDan", operIds, true);
        long checksDone = countCheckedPairs(operIds);
        long surveyDone = countDistinctOperIds("patient_surveys", postopIds, false);
        long visitDone = countVisitDone(postopIds);

        List<Map<String, Object>> metrics = new ArrayList<>();
        metrics.add(metric("operationVolume", "手术量", periodTotal, periodTotal,
                "周期内手术台次（计划时间优先、无计划时间按创建时间）；含急诊与已取消"));
        metrics.add(metric("urgentRate", "急诊占比", urgent, periodTotal,
                "周期内急诊台次 / 周期手术量"));
        metrics.add(metric("cancelRate", "取消率", cancelled, periodTotal,
                "周期内已取消台次（schedule.flag=已取消）/ 周期手术量；取消原因分布为质控记录全量口径"));
        metrics.add(metric("documentRate", "麻醉文书完成率", mazuiDone, periodTotal,
                "周期手术中存在麻醉单的台次 / 周期手术量（ORDB 只读）"));
        metrics.add(metric("preopCheckRate", "术前核查完成率", checksDone,
                periodTotal * StaffExtrasService.CHECK_ITEMS.size(),
                "应用自有库口径：preop_checks 已确认项（按台次+核查项去重）/ 应确认项（周期手术量×"
                        + StaffExtrasService.CHECK_ITEMS.size() + " 项）"));
        metrics.add(metric("surveyRecoveryRate", "随访回收率", surveyDone, postopTotal,
                "应用自有库口径：已回收患者问卷的台次 / 周期已完成（术后）手术量"));
        metrics.add(metric("visitCompletionRate", "术后访视完成率", visitDone, postopTotal,
                "应用自有库口径：访视记录状态 done 的台次 / 周期已完成（术后）手术量"));
        out.put("metrics", metrics);
        out.put("periodOperationTotal", periodTotal);
        out.put("periodPostopTotal", postopTotal);

        List<Map<String, Object>> deptVolume = new ArrayList<>();
        deptCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()))
                .limit(8)
                .forEach(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("dept", e.getKey());
                    m.put("count", e.getValue());
                    deptVolume.add(m);
                });
        out.put("deptVolume", deptVolume);
        out.put("roomUtilization", roomUtilization(periodOps));
        out.put("trend", dailyTrend(periodOps,
                distinctOperIdSet("mazuiDan", operIds, true), fromDate, days));

        // 取消原因：质控记录全量 Top5，rate 为占取消总数比例
        long cancelTotal = ordb.count(
                new Query(Criteria.where("zkItemcode").is("取消手术")), "zhiKongItemData");
        List<Document> cancelRows = ordb.getCollection("zhiKongItemData").aggregate(List.of(
                new Document("$match", new Document("zkItemcode", "取消手术")),
                new Document("$group", new Document("_id", "$text").append("n", new Document("$sum", 1))),
                new Document("$sort", new Document("n", -1)),
                new Document("$limit", 5)
        )).into(new ArrayList<>());
        List<Map<String, Object>> cancels = new ArrayList<>();
        for (Document d : cancelRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("reason", d.get("_id"));
            int n = d.getInteger("n") == null ? 0 : d.getInteger("n");
            m.put("count", n);
            m.put("rate", cancelTotal <= 0 ? null : rate(n, cancelTotal));
            cancels.add(m);
        }
        out.put("cancelReasons", cancels);
        out.put("cancelTotal", cancelTotal);

        Map<String, Object> byDate = new LinkedHashMap<>();
        for (Map<String, Object> row : progress.dailyVolume(days)) {
            byDate.put(String.valueOf(row.get("date")), row.get("count"));
        }
        List<Map<String, Object>> daily = new ArrayList<>();
        for (int i = days - 1; i >= 0; i--) {
            String date = today.minusDays(i).toString();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", date);
            Object count = byDate.get(date);
            m.put("count", count instanceof Number ? ((Number) count).intValue() : 0);
            daily.add(m);
        }
        out.put("dailyVolume", daily);

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("days", days);
        meta.put("from", fromDate.toString());
        meta.put("to", today.toString());
        meta.put("timezone", "Asia/Shanghai");
        meta.put("period", "近" + days + "天（含今日）；旧总量字段为全量累计，dailyVolume 按 createTime");
        meta.put("definition", "周期以计划手术时间 schedule.planTime 落入周期为准，无计划时间以 createTime 兜底；"
                + "比率为百分比，分母为 0 时 rate=null；核查/随访/访视为应用自有库口径，"
                + "取消原因分布为质控记录全量口径（无周期字段）；"
                + "roomUtilization 为同间相邻计划时间差（计划口径、非实际占用），"
                + "trend 为每日急诊占比/麻醉文书完成率，分母 0 时为 null");
        meta.put("source", "ORDB 手术麻醉系统（只读聚合）+ 应用自有库 surgery_mobile");
        meta.put("generatedAt", Instant.now().toString());
        out.put("meta", meta);
        return out;
    }

    /** 周期手术集合：planTime 与 createTime 两路查询后按口径过滤去重。 */
    private List<Document> periodOperations(Instant from, Instant to) {
        Map<String, Document> byId = new LinkedHashMap<>();
        for (Document op : ordb.find(new Query(Criteria.where("schedule.planTime")
                        .gte(java.util.Date.from(from)).lt(java.util.Date.from(to)))
                        .limit(5000), Document.class, "operation")) {
            byId.put(ProgressService.idToString(op.get("_id")), op);
        }
        for (Document op : ordb.find(new Query(Criteria.where("createTime")
                        .gte(java.util.Date.from(from)).lt(java.util.Date.from(to)))
                        .limit(5000), Document.class, "operation")) {
            byId.putIfAbsent(ProgressService.idToString(op.get("_id")), op);
        }
        List<Document> out = new ArrayList<>();
        for (Document op : byId.values()) {
            Document schedule = op.get("schedule", Document.class);
            Instant plan = schedule == null ? null
                    : ProgressService.toInstantValue(schedule.get("planTime"));
            Instant basis = plan != null ? plan
                    : ProgressService.toInstantValue(op.get("createTime"));
            if (basis == null || basis.isBefore(from) || !basis.isBefore(to)) continue;
            out.add(op);
        }
        return out;
    }

    /** 轻量阶段判定（与 ProgressService 口径一致，避免逐台查流水时间）。 */
    private String phaseOf(Document op) {
        Document status = op.get("status", Document.class);
        Document schedule = op.get("schedule", Document.class);
        String statusFlag = status == null ? null : status.getString("flag");
        String scheduleFlag = schedule == null ? null : schedule.getString("flag");
        if ("shuHou".equals(statusFlag)) return "done";
        if ("已取消".equals(scheduleFlag)) return "cancelled";
        if (status != null) {
            if (status.get("outRoomTime") != null) return "outRoom";
            if (status.get("mazuiEndTime") != null) return "anesEnd";
            if (status.get("operEndTime") != null) return "operEnd";
        }
        if ("inRoom".equals(statusFlag)) return "inRoom";
        if ("scheduled".equals(statusFlag) || "已安排".equals(scheduleFlag)) return "scheduled";
        if ("applied".equals(statusFlag)) return "applied";
        return "pending";
    }

    private Map<String, Object> metric(String key, String label, long numerator,
                                       long denominator, String definition) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("numerator", numerator);
        m.put("denominator", denominator);
        m.put("rate", denominator <= 0 ? null : rate(numerator, denominator));
        m.put("definition", definition);
        return m;
    }

    /** 集合中 operId 命中给定台次的去重台次数（ordbColl=true 查 ORDB，否则自有库）。 */
    private long countDistinctOperIds(String collection, List<String> operIds, boolean ordbColl) {
        return distinctOperIdSet(collection, operIds, ordbColl).size();
    }

    private Set<String> distinctOperIdSet(String collection, List<String> operIds,
                                          boolean ordbColl) {
        Set<String> hit = new HashSet<>();
        if (operIds.isEmpty()) return hit;
        MongoTemplate tpl = ordbColl ? ordb : app;
        Set<String> wanted = new HashSet<>(operIds);
        for (Document d : tpl.find(new Query(Criteria.where("operId").in(operIds)),
                Document.class, collection)) {
            String id = d.getString("operId");
            if (id != null && wanted.contains(id)) hit.add(id);
        }
        return hit;
    }

    /**
     * 手术间利用率/周转（计划口径）：同手术间相邻台次计划时间差为周转间隔样本，
     * 非实际占用时长；已取消台次不计，间隔须在 (0, 12h] 内；
     * 样本（间隔数）少于 2 时 avg/median 为 null，不冒充。
     */
    static List<Map<String, Object>> roomUtilization(List<Document> periodOps) {
        Map<String, List<Instant>> byRoom = new java.util.TreeMap<>();
        Map<String, Long> counts = new HashMap<>();
        for (Document op : periodOps) {
            Document schedule = op.get("schedule", Document.class);
            if (schedule == null) continue;
            if ("已取消".equals(schedule.getString("flag"))) continue;
            String room = schedule.getString("operRoom");
            if (room == null || room.isBlank()) room = "未记录手术间";
            counts.merge(room, 1L, Long::sum);
            Instant plan = ProgressService.toInstantValue(schedule.get("planTime"));
            if (plan != null) {
                byRoom.computeIfAbsent(room, k -> new ArrayList<>()).add(plan);
            } else {
                byRoom.putIfAbsent(room, new ArrayList<>());
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            List<Instant> times = byRoom.getOrDefault(e.getKey(), List.of());
            List<Double> gaps = turnoverGapsMinutes(times);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("room", e.getKey());
            m.put("count", e.getValue());
            m.put("avgTurnoverMinutes", gaps.size() < 2 ? null : round1(mean(gaps)));
            m.put("medianTurnoverMinutes", gaps.size() < 2 ? null : round1(median(gaps)));
            m.put("turnoverSamples", gaps.size());
            m.put("definition", "同手术间相邻台次计划时间差（分钟，计划口径、非实际占用）；"
                    + "已取消不计，间隔须在 0-12 小时内，样本少于 2 时不计算均值/中位数");
            out.add(m);
        }
        out.sort((a, b) -> Long.compare(
                ((Number) b.get("count")).longValue(),
                ((Number) a.get("count")).longValue()));
        return out;
    }

    static List<Double> turnoverGapsMinutes(List<Instant> planTimes) {
        List<Instant> sorted = new ArrayList<>(planTimes);
        sorted.sort(Comparator.naturalOrder());
        List<Double> gaps = new ArrayList<>();
        for (int i = 1; i < sorted.size(); i++) {
            double minutes = (sorted.get(i).toEpochMilli()
                    - sorted.get(i - 1).toEpochMilli()) / 60000.0;
            if (minutes > 0 && minutes <= 12 * 60) gaps.add(minutes);
        }
        return gaps;
    }

    static double mean(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    static double median(List<Double> values) {
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        int n = sorted.size();
        if (n == 0) return 0;
        return n % 2 == 1 ? sorted.get(n / 2)
                : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    /**
     * 每日趋势：急诊占比与麻醉文书完成率（百分比），
     * 归属日期按周期口径（计划时间优先、无则创建时间），分母 0 时为 null。
     */
    static List<Map<String, Object>> dailyTrend(List<Document> periodOps,
                                                Set<String> mazuiOperIds,
                                                LocalDate fromDate, int days) {
        Map<String, long[]> byDate = new LinkedHashMap<>();
        for (int i = 0; i < days; i++) {
            byDate.put(fromDate.plusDays(i).toString(), new long[3]);
        }
        for (Document op : periodOps) {
            Document schedule = op.get("schedule", Document.class);
            Instant plan = schedule == null ? null
                    : ProgressService.toInstantValue(schedule.get("planTime"));
            Instant basis = plan != null ? plan
                    : ProgressService.toInstantValue(op.get("createTime"));
            if (basis == null) continue;
            String date = basis.atZone(ZONE).toLocalDate().toString();
            long[] agg = byDate.get(date);
            if (agg == null) continue;
            agg[0]++;
            Document applied = op.get("appliedInfo", Document.class);
            if (applied != null && "urgent".equals(applied.getString("type"))) agg[1]++;
            String operId = ProgressService.idToString(op.get("_id"));
            if (operId != null && mazuiOperIds.contains(operId)) agg[2]++;
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, long[]> e : byDate.entrySet()) {
            long total = e.getValue()[0];
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", e.getKey());
            m.put("count", total);
            m.put("urgentRate", total <= 0 ? null
                    : Math.round(e.getValue()[1] * 10000.0 / total) / 100.0);
            m.put("documentRate", total <= 0 ? null
                    : Math.round(e.getValue()[2] * 10000.0 / total) / 100.0);
            out.add(m);
        }
        return out;
    }

    /** preop_checks 已确认项数（按台次+核查项去重，防多人重复确认超分母）。 */
    private long countCheckedPairs(List<String> operIds) {
        if (operIds.isEmpty()) return 0;
        Set<String> pairs = new HashSet<>();
        for (Document d : app.find(new Query(Criteria.where("operId").in(operIds)),
                Document.class, "preop_checks")) {
            if (Boolean.TRUE.equals(d.getBoolean("checked"))
                    && StaffExtrasService.CHECK_ITEMS.contains(d.getString("item"))) {
                pairs.add(d.getString("operId") + "|" + d.getString("item"));
            }
        }
        return pairs.size();
    }

    private long countVisitDone(List<String> postopIds) {
        if (postopIds.isEmpty()) return 0;
        Set<String> hit = new HashSet<>();
        for (Document d : app.find(new Query(Criteria.where("operId").in(postopIds)
                        .and("status").is("done")),
                Document.class, "staff_visit_records")) {
            if (d.getString("operId") != null) hit.add(d.getString("operId"));
        }
        return hit.size();
    }

    private double rate(long numerator, long denominator) {
        if (denominator <= 0) return 0;
        return Math.round(numerator * 10000.0 / denominator) / 100.0;
    }
}
