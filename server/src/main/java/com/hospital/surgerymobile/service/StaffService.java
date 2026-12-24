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

    /** 质控/工作量看板（本地聚合，只读）。比率注明分母，dailyVolume 补零近14天。 */
    public Map<String, Object> stats(String token) {
        requireStaff(token);
        Map<String, Object> out = new LinkedHashMap<>();
        long operationTotal = ordb.count(new Query(), "operation");
        long mazuiDanTotal = ordb.count(new Query(), "mazuiDan");
        long urgentCount = ordb.count(
                new Query(Criteria.where("appliedInfo.type").is("urgent")), "operation");
        out.put("operationTotal", operationTotal);
        out.put("mazuiDanTotal", mazuiDanTotal);
        out.put("urgentCount", urgentCount);
        out.put("urgentRate", rate(urgentCount, operationTotal));
        out.put("urgentRateDenominator", operationTotal);
        out.put("documentRate", rate(mazuiDanTotal, operationTotal));
        out.put("documentRateDenominator", operationTotal);
        out.put("documentRateNote", "麻醉单总数 / 手术总数（全量累计，非完成率口径，待院方确认）");
        LocalDate today = LocalDate.now(ZONE);
        out.put("todaySchedule", ordb.count(new Query(Criteria.where("schedule.planTime")
                .gte(java.util.Date.from(today.atStartOfDay(ZONE).toInstant()))
                .lt(java.util.Date.from(today.plusDays(1).atStartOfDay(ZONE).toInstant()))),
                "operation"));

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
            m.put("count", d.getInteger("n"));
            cancels.add(m);
        }
        out.put("cancelReasons", cancels);

        Map<String, Object> byDate = new LinkedHashMap<>();
        for (Map<String, Object> row : progress.dailyVolume(14)) {
            byDate.put(String.valueOf(row.get("date")), row.get("count"));
        }
        List<Map<String, Object>> daily = new ArrayList<>();
        for (int i = 13; i >= 0; i--) {
            String date = today.minusDays(i).toString();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", date);
            Object count = byDate.get(date);
            m.put("count", count instanceof Number ? ((Number) count).intValue() : 0);
            daily.add(m);
        }
        out.put("dailyVolume", daily);

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("period", "累计总量；dailyVolume 为近14天（含今日，按 createTime）");
        meta.put("source", "ORDB 手术麻醉系统（只读聚合）");
        meta.put("generatedAt", Instant.now().toString());
        out.put("meta", meta);
        return out;
    }

    private double rate(long numerator, long denominator) {
        if (denominator <= 0) return 0;
        return Math.round(numerator * 10000.0 / denominator) / 100.0;
    }
}
