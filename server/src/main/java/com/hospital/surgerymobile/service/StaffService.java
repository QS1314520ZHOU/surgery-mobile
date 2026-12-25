package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.LoginRequest;
import com.hospital.surgerymobile.security.HandAnesPassword;
import com.hospital.surgerymobile.security.LoginThrottle;
import com.hospital.surgerymobile.security.SessionExpiry;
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

    /**
     * 取消相关质控码（按优先级）。真库联调确认：{@code 取消手术} 码库内 0 条，
     * 真实码为入室后麻醉取消 / 麻醉开始后手术取消且 text 几乎全空
     * （见 docs/INTEGRATION_TEST_REPORT.md 第 3 节）；取消原因实际落点待院方确认。
     */
    static final List<String> CANCEL_ZK_CODES =
            List.of("入室后麻醉取消", "麻醉开始后手术取消", "取消手术");

    private final MongoTemplate ordb;
    private final MongoTemplate app;
    private final ProgressService progress;
    private final PatientService patientService;
    private final String demoPassword;
    private final boolean demoPasswordEnabled;
    private final LoginThrottle throttle = new LoginThrottle();

    /** 医护会话有效期（小时），默认 12 小时，院方确认后调整。 */
    @Value("${surgery.session.staff-ttl-hours:12}")
    private long staffTtlHours = 12;

    @org.springframework.beans.factory.annotation.Autowired
    public StaffService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                        ProgressService progress, PatientService patientService,
                        @Value("${surgery.staff-demo-password:}") String demoPassword,
                        @Value("${surgery.staff-demo-enabled:false}")
                        boolean demoPasswordEnabled) {
        this.ordb = ordbTemplate;
        this.app = appTemplate;
        this.progress = progress;
        this.patientService = patientService;
        this.demoPassword = demoPassword == null ? "" : demoPassword;
        this.demoPasswordEnabled = demoPasswordEnabled;
    }

    /** 兼容旧构造（测试/手工装配）：演示密码默认关闭。 */
    public StaffService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                        ProgressService progress, PatientService patientService,
                        String demoPassword) {
        this(ordbTemplate, appTemplate, progress, patientService, demoPassword, false);
    }

    /**
     * 登录校验顺序：
     * 1) 手麻 account.pwd = MD5(明文) 大写 hex（正式复用）
     * 2) 演示密码（仅 surgery.staff-demo-enabled=true 且配置了
     *    surgery.staff-demo-password 时生效，默认关闭，仅限本地联调）
     */
    public Map<String, Object> login(LoginRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("缺少登录信息");
        }
        if (req.getLoginName() == null || req.getLoginName().trim().isEmpty()) {
            throw new IllegalArgumentException("请输入工号/登录名");
        }
        if (req.getLoginName().trim().length() > 64) {
            throw new IllegalArgumentException("工号/登录名不合法");
        }
        if (req.getPassword() == null || req.getPassword().isEmpty()) {
            throw new IllegalArgumentException("请输入密码");
        }
        if (req.getPassword().length() > 128) {
            throw new IllegalArgumentException("密码不合法");
        }
        String key = req.getLoginName().trim();
        throttle.check(key);
        // 只按工号/登录名匹配：姓名不唯一，按 trueName 登录会命中同名
        // 任意账号（弱口令账号间可串号），故不再支持姓名登录。
        Document account = ordb.findOne(
                new Query(new Criteria().orOperator(
                        Criteria.where("loginName").is(key),
                        Criteria.where("workID").is(key)
                )),
                Document.class,
                "account");
        if (account == null || !Boolean.TRUE.equals(account.getBoolean("canLogin"))) {
            throttle.recordFailure(key);
            throw new SecurityException("账号不存在或不可登录");
        }

        String raw = req.getPassword() == null ? "" : req.getPassword();
        String stored = account.getString("pwd");
        boolean ok = HandAnesPassword.matches(raw, stored);
        if (!ok && demoPasswordEnabled && !demoPassword.isEmpty()
                && demoPassword.equals(raw)) {
            ok = true; // 本地演示通道（默认关闭，见构造注释）
        }
        if (!ok) {
            throttle.recordFailure(key);
            throw new SecurityException("密码错误（与手麻系统同一套口令）");
        }
        throttle.recordSuccess(key);

        String token = UUID.randomUUID().toString().replace("-", "");
        String staffId = account.getString("loginName");
        Document session = new Document()
                .append("token", token)
                .append("staffId", staffId)
                .append("trueName", account.getString("trueName"))
                .append("role", account.getString("role"))
                .append("officeName", account.getString("officeName"))
                .append("deptCode", account.getString("deptCode"))
                .append("createdAt", Instant.now().toString())
                .append("expiresAt", SessionExpiry.expiresAt(
                        Instant.now(), staffTtlHours));
        replaceSession(staffId, token, session);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", token);
        out.put("user", user(account));
        return out;
    }

    /**
     * 微信已绑定医护免密登录：按 staffId（loginName）复用 staff_sessions 发新 token。
     * 未接统一认证前，绑定关系由首次口令登录 + bindTicket 建立，见 docs/MINIPROGRAM.md。
     */
    public Map<String, Object> issueSessionForStaff(String staffId) {
        if (staffId == null || staffId.trim().isEmpty()) {
            throw new IllegalArgumentException("微信绑定缺少医护账号，请重新登录绑定");
        }
        Document account = ordb.findOne(
                new Query(Criteria.where("loginName").is(staffId.trim())),
                Document.class, "account");
        if (account == null || !Boolean.TRUE.equals(account.getBoolean("canLogin"))) {
            throw new IllegalArgumentException("账号不存在或不可登录，请重新登录绑定");
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        Document session = new Document()
                .append("token", token)
                .append("staffId", account.getString("loginName"))
                .append("trueName", account.getString("trueName"))
                .append("role", account.getString("role"))
                .append("officeName", account.getString("officeName"))
                .append("deptCode", account.getString("deptCode"))
                .append("createdAt", Instant.now().toString())
                .append("expiresAt", SessionExpiry.expiresAt(
                        Instant.now(), staffTtlHours))
                .append("via", "wechat");
        replaceSession(account.getString("loginName"), token, session);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", token);
        out.put("user", user(account));
        return out;
    }

    /**
     * 会话单例原子替换：先清同医护的其它会话（含历史重复），再 replaceOne
     * upsert。原 deleteMany+insertOne 并发登录会留下两个有效 token；
     * 唯一索引 staff_sessions.staffId + duplicate key 重试收敛后只剩一个。
     */
    private void replaceSession(String staffId, String token, Document session) {
        app.getCollection("staff_sessions").deleteMany(new Document("staffId", staffId)
                .append("token", new Document("$ne", token)));
        MongoWrites.replaceUpsert(app.getCollection("staff_sessions"),
                new Document("staffId", staffId), session);
    }

    public Document requireStaff(String token) {
        if (token == null || token.trim().isEmpty()) throw new SecurityException("未登录");
        Document s = app.findOne(
                new Query(Criteria.where("token").is(token)),
                Document.class,
                "staff_sessions");
        if (s == null) throw new SecurityException("登录已失效");
        if (SessionExpiry.isExpired(s, staffTtlHours, Instant.now())) {
            throw new SecurityException("登录已过期，请重新登录");
        }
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
        LocalDate date;
        if (dateStr == null || dateStr.trim().isEmpty()) {
            date = LocalDate.now(ZONE);
        } else {
            try {
                date = LocalDate.parse(dateStr.trim());
            } catch (java.time.format.DateTimeParseException e) {
                throw new IllegalArgumentException("date 须为 yyyy-MM-dd");
            }
        }
        Instant start = date.atStartOfDay(ZONE).toInstant();
        Instant end = date.plusDays(1).atStartOfDay(ZONE).toInstant();

        // 单日排班安全上限：防异常数据/误查导致无界加载；命中上限时 truncated=true 明示。
        List<Document> ops = ordb.find(
                new Query(Criteria.where("schedule.planTime")
                        .gte(java.util.Date.from(start))
                        .lt(java.util.Date.from(end)))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.ASC,
                                "schedule.planTime"))
                        .limit(2000),
                Document.class,
                "operation");
        List<Map<String, Object>> timelines = progress.buildTimelines(ops);

        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            Document op = ops.get(i);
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
            row.put("phaseLabel", timelines.get(i).get("phaseLabel"));
            list.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date.toString());
        out.put("list", list);
        out.put("total", list.size());
        out.put("truncated", ops.size() >= 2000);
        return out;
    }

    /** 患者卡片列表：关键词可选。 */
    public Map<String, Object> patients(String token, String keyword) {
        requireStaff(token);
        Query query = new Query();
        if (keyword != null && keyword.trim().length() > 50) {
            throw new IllegalArgumentException("搜索关键词过长");
        }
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
        List<Map<String, Object>> timelines = progress.buildTimelines(ops);
        // 麻醉单 ASA/方式一次 $in 批量取，替代逐台 findOne（原上限 50 台 = 50 次查询）。
        Map<String, Document> mazuiByOper = new HashMap<>();
        List<String> hexIds = new ArrayList<>();
        for (Document op : ops) {
            String id = ProgressService.idToString(op.get("_id"));
            if (id != null && id.matches("[0-9a-fA-F]{24}")) hexIds.add(id);
        }
        if (!hexIds.isEmpty()) {
            Query mzQuery = new Query(Criteria.where("operId").in(hexIds));
            mzQuery.fields().include("operId", "asa", "mazuiMethod");
            List<Document> mzDocs = ordb.find(mzQuery, Document.class, "mazuiDan");
            if (mzDocs != null) {
                for (Document mz : mzDocs) {
                    if (mz.getString("operId") != null) {
                        mazuiByOper.putIfAbsent(mz.getString("operId"), mz);
                    }
                }
            }
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            Document op = ops.get(i);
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
            Document mz = operId == null ? null : mazuiByOper.get(operId);
            if (mz != null) {
                row.put("asa", mz.getString("asa"));
                row.put("mazuiMethod", mz.getString("mazuiMethod"));
            }
            row.put("phaseLabel", timelines.get(i).get("phaseLabel"));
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
        if (op == null) throw new ApiException(404, "手术记录不存在");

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
        out.put("source", "ORDB." + coll + "（原系统只读）");
        Map<String, Object> times = StaffWorkbenchService.documentTimes(doc);
        out.put("updatedAt", times.get("updatedAt"));
        out.put("updatedAtField", times.get("updatedAtField"));
        out.put("createdAt", times.get("createdAt"));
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
        out.put("documentRateNote", "有麻醉记录的手术台次 ÷ 手术总台次（累计口径）");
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
        List<String> cancelledIds = new ArrayList<>();
        Map<String, Long> deptCounts = new HashMap<>();
        for (Document op : periodOps) {
            String operId = ProgressService.idToString(op.get("_id"));
            if (operId != null) operIds.add(operId);
            Document applied = op.get("appliedInfo", Document.class);
            Document schedule = op.get("schedule", Document.class);
            if (applied != null && "urgent".equals(applied.getString("type"))) urgent++;
            if (schedule != null && "已取消".equals(schedule.getString("flag"))) {
                cancelled++;
                if (operId != null) cancelledIds.add(operId);
            }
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
                "统计周期内的手术台次（含急诊与已取消）；按计划手术日期归集"));
        metrics.add(metric("urgentRate", "急诊占比", urgent, periodTotal,
                "周期内急诊台次 ÷ 周期手术量"));
        metrics.add(metric("cancelRate", "取消率", cancelled, periodTotal,
                "周期内已取消台次 ÷ 周期手术量"));
        metrics.add(metric("documentRate", "麻醉文书完成率", mazuiDone, periodTotal,
                "已有麻醉记录的台次 ÷ 周期手术量"));
        metrics.add(metric("preopCheckRate", "术前核查完成率", checksDone,
                periodTotal * StaffExtrasService.CHECK_ITEMS.size(),
                "已勾选的术前核查项 ÷ 应核查项（每台 " + StaffExtrasService.CHECK_ITEMS.size() + " 项）"));
        metrics.add(metric("surveyRecoveryRate", "随访回收率", surveyDone, postopTotal,
                "已回收患者问卷的台次 ÷ 周期已完成手术"));
        metrics.add(metric("visitCompletionRate", "术后访视完成率", visitDone, postopTotal,
                "已完成访视的台次 ÷ 周期已完成手术"));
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
        out.put("workload", workload(periodOps, deptCounts, personWorkload(from, to)));
        out.put("trend", dailyTrend(periodOps,
                distinctOperIdSet("mazuiDan", operIds, true), fromDate, days));

        // 取消原因（口径修复，见联调报告第 3 节）：分子与 cancelRate 统一为
        // 周期内 schedule.flag=已取消 的手术，cancelTotal 与之对齐；原因依次取
        // zhiKongItemData 中取消相关码的 text，无 text 用码名、无记录归「原因未记录」。
        // ORDB 只读；取消原因实际落点与 operId 关联字段待院方确认。
        long cancelTotal = cancelled;
        List<Document> cancelRows = cancelledIds.isEmpty() ? List.of()
                : ordb.find(new Query(new Criteria().andOperator(
                        Criteria.where("operId").in(cancelledIds),
                        Criteria.where("zkItemcode").in(CANCEL_ZK_CODES))),
                        Document.class, "zhiKongItemData");
        out.put("cancelReasons",
                cancelReasonDistribution(cancelledIds, cancelRows, cancelTotal));
        out.put("cancelTotal", cancelTotal);
        out.put("cancelReasonNote", "分母为统计周期内已取消的手术台次；未填写具体原因的计入「原因未记录」。");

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
        meta.put("period", "近" + days + "天（含今日）· 按手术日期统计");
        meta.put("definition", "统计周期以计划手术日期为准；比率分母为 0 时不显示。"
                + "术前核查、随访、访视来自本系统记录；取消原因与手术量同周期。"
                + "手术间周转为相邻台次计划时间间隔（非实际占用），样本不足不计算。");
        meta.put("source", "手术麻醉系统（只读）+ 本系统业务记录");
        meta.put("generatedAt", Instant.now().toString());
        out.put("meta", meta);
        return out;
    }

    /**
     * 单台已取消手术的原因归类（纯函数）。
     * 按 {@link #CANCEL_ZK_CODES} 优先级取首个命中的质控记录：
     * text 非空用 text；无 text 用「码名（原因未填写）」；无任何记录归「原因未记录」。
     */
    static String classifyCancelReason(List<Document> rowsForOp) {
        if (rowsForOp != null) {
            for (String code : CANCEL_ZK_CODES) {
                for (Document row : rowsForOp) {
                    if (row != null && code.equals(row.getString("zkItemcode"))) {
                        String text = row.getString("text");
                        return text == null || text.isBlank()
                                ? code + "（原因未填写）" : text.trim();
                    }
                }
            }
        }
        return "原因未记录";
    }

    /**
     * 取消原因分布（纯函数）：每台已取消手术归一类，count 合计 = cancelTotal，
     * rate 为占已取消总数的百分比，分母为 0 时返回空列表（不画假率）。
     * cancelledIds 少于 cancelTotal（无 operId 无法关联）时差额归「原因未记录」。
     */
    static List<Map<String, Object>> cancelReasonDistribution(
            List<String> cancelledIds, List<Document> zkRows, long cancelTotal) {
        if (cancelTotal <= 0) return List.of();
        Map<String, List<Document>> byOperId = new HashMap<>();
        if (zkRows != null) {
            for (Document row : zkRows) {
                if (row == null) continue;
                Object operId = row.get("operId");
                if (operId != null) {
                    byOperId.computeIfAbsent(String.valueOf(operId),
                            k -> new ArrayList<>()).add(row);
                }
            }
        }
        Map<String, Long> counts = new HashMap<>();
        long classified = 0;
        if (cancelledIds != null) {
            for (String operId : new HashSet<>(cancelledIds)) {
                counts.merge(classifyCancelReason(byOperId.get(operId)), 1L, Long::sum);
                classified++;
            }
        }
        if (classified < cancelTotal) {
            counts.merge("原因未记录", cancelTotal - classified, Long::sum);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("reason", e.getKey());
                    m.put("count", e.getValue());
                    m.put("rate", rate(e.getValue(), cancelTotal));
                    out.add(m);
                });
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
        Query q = new Query(Criteria.where("operId").in(operIds));
        q.fields().include("operId");
        for (Document d : tpl.find(q, Document.class, collection)) {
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
            m.put("definition", "同手术间相邻台次的计划时间间隔（分钟）；已取消不计，样本不足 2 次不计算");
            out.add(m);
        }
        out.sort((a, b) -> Long.compare(
                ((Number) b.get("count")).longValue(),
                ((Number) a.get("count")).longValue()));
        return out;
    }


    /**
     * S11 工作量与效率：按科室（全量）/手术间台次；人员维度为自有库应用内操作量；
     * 占用时长仅取 status.inRoomTime/outRoomTime 成对且合理的样本，
     * 样本不足 2 时不展示均值/中位数。利用率需院方开放时段，不推算。
     */
    static Map<String, Object> workload(List<Document> periodOps,
                                        Map<String, Long> deptCounts) {
        return workload(periodOps, deptCounts, List.of());
    }

    static Map<String, Object> workload(List<Document> periodOps,
                                        Map<String, Long> deptCounts,
                                        List<Map<String, Object>> personRows) {
        List<Map<String, Object>> byDept = new ArrayList<>();
        deptCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()))
                .forEach(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("dept", e.getKey());
                    m.put("count", e.getValue());
                    byDept.add(m);
                });
        List<Map<String, Object>> byRoom = new ArrayList<>();
        for (Map<String, Object> r : roomUtilization(periodOps)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("room", r.get("room"));
            m.put("count", r.get("count"));
            byRoom.add(m);
        }
        List<Double> occupancy = new ArrayList<>();
        long excluded = 0;
        for (Document op : periodOps) {
            Document schedule = op.get("schedule", Document.class);
            if (schedule != null && "已取消".equals(schedule.getString("flag"))) continue;
            Document status = op.get("status", Document.class);
            Instant in = status == null ? null
                    : ProgressService.toInstantValue(status.get("inRoomTime"));
            Instant outT = status == null ? null
                    : ProgressService.toInstantValue(status.get("outRoomTime"));
            if (in != null && outT != null && outT.isAfter(in)) {
                double minutes = (outT.toEpochMilli() - in.toEpochMilli()) / 60000.0;
                if (minutes > 0 && minutes <= 24 * 60) {
                    occupancy.add(minutes);
                    continue;
                }
            }
            excluded++;
        }
        Map<String, Object> occ = new LinkedHashMap<>();
        occ.put("available", occupancy.size() >= 2);
        occ.put("samples", occupancy.size());
        occ.put("excluded", excluded);
        occ.put("avgMinutes", occupancy.size() < 2 ? null : round1(mean(occupancy)));
        occ.put("medianMinutes", occupancy.size() < 2 ? null : round1(median(occupancy)));
        occ.put("definition", "占用时长仅统计进出室时间成对记录且时长在 24 小时内的台次；"
                + "已取消不计，缺失/异常时间计入 excluded；样本不足 2 不展示");
        Map<String, Object> person = new LinkedHashMap<>();
        person.put("available", personRows != null && !personRows.isEmpty());
        person.put("list", personRows == null ? List.of() : personRows);
        person.put("note", personRows == null || personRows.isEmpty()
                ? "统计周期内自有库无可归属到人的应用内操作记录，人员工作量为空，不推算手术归属"
                : "人员维度为应用内操作量（访视分配/完成、待办处理、核查确认、交接确认、"
                        + "咨询回复、准备发布），非临床工作量，不推算手术归属；"
                        + "部分记录仅有姓名，同名人员可能合并");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("byDept", byDept);
        out.put("byRoom", byRoom);
        out.put("byPerson", person);
        out.put("occupancy", occ);
        out.put("utilizationNote", "手术间利用率需院方提供开放时段，资料不足不展示推算值；"
                + "周转间隔见 roomUtilization（计划口径）");
        return out;
    }

    /**
     * 周期内自有库可归属记录的人员操作量（应用内口径，非临床工作量）。
     * 原实现 6 个集合各 limit(10000) 全量拉回内存再按时间过滤；
     * 改为按各集合时间字段（ISO 字符串）下推宽窗过滤 + 字段投影，
     * 精确周期判定仍由 aggregatePersonWorkload 解析时间完成。
     * 宽窗各放宽 1 天：ISO 字符串字典序与时间序在秒内小数位有偏差，
     * 放宽后保证是真超集，不漏周期内记录。
     */
    private List<Map<String, Object>> personWorkload(Instant from, Instant to) {
        String lo = from.minusSeconds(24 * 3600).toString();
        String hi = to.plusSeconds(24 * 3600).toString();
        return aggregatePersonWorkload(
                workloadDocs("staff_visit_records", lo, hi,
                        new String[]{"updatedAt", "visitedAt"},
                        "assignee", "status", "visitedBy", "updatedAt", "visitedAt"),
                workloadDocs("staff_task_processes", lo, hi,
                        new String[]{"claimedAt", "processedAt"},
                        "claimedBy", "staffId", "claimedAt", "status",
                        "processedBy", "processedAt"),
                workloadDocs("preop_checks", lo, hi,
                        new String[]{"updatedAt"},
                        "staffName", "staffId", "checked", "updatedAt"),
                workloadDocs("staff_handovers", lo, hi,
                        new String[]{"confirmedAt"},
                        "status", "confirmedBy", "confirmedAt"),
                workloadDocs("consult_messages", lo, hi,
                        new String[]{"repliedAt"},
                        "repliedBy", "repliedAt"),
                workloadDocs("prep_publications", lo, hi,
                        new String[]{"publishedAt"},
                        "publishedBy", "staffId", "publishedAt"),
                from, to);
    }

    /** 时间字段任一落在 [lo,hi) 的文档（投影裁剪，安全上限 10000）。 */
    private List<Document> workloadDocs(String collection, String lo, String hi,
                                        String[] timeFields, String... include) {
        Criteria[] any = new Criteria[timeFields.length];
        for (int i = 0; i < timeFields.length; i++) {
            any[i] = Criteria.where(timeFields[i]).gte(lo).lt(hi);
        }
        Query q = new Query(new Criteria().orOperator(any)).limit(10000);
        q.fields().include(include);
        List<Document> docs = app.find(q, Document.class, collection);
        return docs == null ? List.of() : docs;
    }

    /**
     * 纯函数聚合：按姓名归集（有 staffId 时一并记录），时间落在 [from,to) 才计数；
     * 字段缺失不计数、不推断。返回按 total 倒序的行列表，无记录为空列表。
     */
    static List<Map<String, Object>> aggregatePersonWorkload(
            List<Document> visits, List<Document> tasks, List<Document> checks,
            List<Document> handovers, List<Document> consults,
            List<Document> preps, Instant from, Instant to) {
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        if (visits != null) {
            for (Document d : visits) {
                countPerson(byName, d.getString("assignee"), null,
                        "visitAssigned", d.getString("updatedAt"), from, to);
                if ("done".equals(d.getString("status"))) {
                    countPerson(byName, d.getString("visitedBy"), null,
                            "visitCompleted", d.getString("visitedAt"), from, to);
                }
            }
        }
        if (tasks != null) {
            for (Document d : tasks) {
                countPerson(byName, d.getString("claimedBy"), d.getString("staffId"),
                        "taskClaimed", d.getString("claimedAt"), from, to);
                if ("processed".equals(d.getString("status"))) {
                    countPerson(byName, d.getString("processedBy"),
                            d.getString("staffId"), "taskProcessed",
                            d.getString("processedAt"), from, to);
                }
            }
        }
        if (checks != null) {
            for (Document d : checks) {
                if (Boolean.TRUE.equals(d.getBoolean("checked"))) {
                    countPerson(byName, d.getString("staffName"),
                            d.getString("staffId"), "checkConfirmed",
                            d.getString("updatedAt"), from, to);
                }
            }
        }
        if (handovers != null) {
            for (Document d : handovers) {
                if ("confirmed".equals(d.getString("status"))) {
                    countPerson(byName, d.getString("confirmedBy"), null,
                            "handoverConfirmed", d.getString("confirmedAt"),
                            from, to);
                }
            }
        }
        if (consults != null) {
            for (Document d : consults) {
                countPerson(byName, d.getString("repliedBy"), null,
                        "consultReplied", d.getString("repliedAt"), from, to);
            }
        }
        if (preps != null) {
            for (Document d : preps) {
                countPerson(byName, d.getString("publishedBy"),
                        d.getString("staffId"), "prepPublished",
                        d.getString("publishedAt"), from, to);
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>(byName.values());
        for (Map<String, Object> row : rows) {
            long total = 0;
            for (String key : List.of("visitAssigned", "visitCompleted",
                    "taskClaimed", "taskProcessed", "checkConfirmed",
                    "handoverConfirmed", "consultReplied", "prepPublished")) {
                total += ((Number) row.get(key)).longValue();
            }
            row.put("total", total);
        }
        rows.removeIf(r -> ((Number) r.get("total")).longValue() == 0);
        rows.sort(Comparator.comparingLong(
                (Map<String, Object> r) -> ((Number) r.get("total")).longValue())
                .reversed());
        return rows;
    }

    private static void countPerson(Map<String, Map<String, Object>> byName,
                                    String name, String staffId, String key,
                                    String at, Instant from, Instant to) {
        if (name == null || name.isBlank()) return;
        Instant t = ProgressService.toInstantValue(at);
        if (t == null || t.isBefore(from) || !t.isBefore(to)) return;
        Map<String, Object> row = byName.computeIfAbsent(name.trim(), n -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("staffName", n);
            m.put("staffId", null);
            for (String k : List.of("visitAssigned", "visitCompleted",
                    "taskClaimed", "taskProcessed", "checkConfirmed",
                    "handoverConfirmed", "consultReplied", "prepPublished")) {
                m.put(k, 0L);
            }
            return m;
        });
        if (row.get("staffId") == null && staffId != null && !staffId.isBlank()) {
            row.put("staffId", staffId);
        }
        row.put(key, ((Number) row.get(key)).longValue() + 1);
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
        Query q = new Query(Criteria.where("operId").in(operIds));
        q.fields().include("operId", "item", "checked");
        for (Document d : app.find(q, Document.class, "preop_checks")) {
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
        Query q = new Query(Criteria.where("operId").in(postopIds)
                .and("status").is("done"));
        q.fields().include("operId");
        for (Document d : app.find(q, Document.class, "staff_visit_records")) {
            if (d.getString("operId") != null) hit.add(d.getString("operId"));
        }
        return hit.size();
    }

    private static double rate(long numerator, long denominator) {
        if (denominator <= 0) return 0;
        return Math.round(numerator * 10000.0 / denominator) / 100.0;
    }
}
