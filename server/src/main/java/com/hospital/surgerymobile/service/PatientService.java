package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.BindRequest;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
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

/** 病人端：绑定、手术列表、进度、宣教、消息。 */
@Service
public class PatientService {

    private final MongoTemplate ordb;
    private final MongoTemplate app;
    private final ProgressService progress;
    private final String mockCode;

    public PatientService(MongoTemplate ordbTemplate, MongoTemplate appTemplate,
                          ProgressService progress,
                          @Value("${surgery.mock-sms-code}") String mockCode) {
        this.ordb = ordbTemplate;
        this.app = appTemplate;
        this.progress = progress;
        this.mockCode = mockCode;
    }

    /** 本地演示：直接返回固定验证码（无短信通道）。 */
    public Map<String, Object> sendSms(BindRequest req) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("maskedPhone", "1**********（演示环境不发送真实短信）");
        m.put("demoCode", mockCode);
        return m;
    }

    public Map<String, Object> bind(BindRequest req) {
        if (req.getVisitID() == null || req.getVisitID().trim().isEmpty()) {
            throw new IllegalArgumentException("请输入住院号");
        }
        if (req.getName() == null || req.getName().trim().isEmpty()) {
            throw new IllegalArgumentException("请输入姓名");
        }
        if (req.getSmsCode() != null && !req.getSmsCode().trim().isEmpty()
                && !req.getSmsCode().trim().equals(mockCode)) {
            throw new IllegalArgumentException("验证码错误（演示验证码见发送接口）");
        }

        String visitID = req.getVisitID().trim();
        List<Document> ops = ordb.find(
                new Query(Criteria.where("visitID").is(visitID)),
                Document.class,
                "operation");
        Document match = null;
        String last4 = req.getIdCardLast4() == null ? "" : req.getIdCardLast4().trim();
        for (Document op : ops) {
            Document patient = op.get("patient", Document.class);
            if (patient == null) continue;
            String name = patient.getString("name");
            String socialId = patient.getString("socialId");
            boolean nameOk = req.getName().trim().equals(name);
            boolean idOk = last4.isEmpty()
                    || (socialId != null && socialId.endsWith(last4));
            if (nameOk && idOk) {
                match = op;
                break;
            }
        }
        if (match == null) {
            throw new IllegalArgumentException("未找到匹配的住院手术记录，请核对住院号/姓名/身份证后四位");
        }

        Document patient = match.get("patient", Document.class);
        String token = UUID.randomUUID().toString().replace("-", "");
        Document binding = new Document()
                .append("token", token)
                .append("visitID", visitID)
                .append("patientID", match.getString("patientID"))
                .append("name", patient.getString("name"))
                .append("createdAt", Instant.now().toString())
                .append("lastAccessAt", Instant.now().toString());
        app.getCollection("bindings").deleteMany(new Document("visitID", visitID));
        app.getCollection("bindings").insertOne(binding);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", token);
        out.put("profile", profile(match));
        return out;
    }

    public Document requireBinding(String token) {
        if (token == null || token.trim().isEmpty()) {
            throw new SecurityException("未登录");
        }
        Document b = app.findOne(
                new Query(Criteria.where("token").is(token)),
                Document.class,
                "bindings");
        if (b == null) {
            throw new SecurityException("登录已失效，请重新绑定");
        }
        app.getCollection("bindings").updateOne(
                new Document("token", token),
                new Document("$set", new Document("lastAccessAt", Instant.now().toString())));
        return b;
    }

    public List<Map<String, Object>> mySurgeries(String token) {
        Document b = requireBinding(token);
        Query q = new Query(Criteria.where("visitID").is(b.getString("visitID")))
                .with(org.springframework.data.domain.Sort.by(
                        org.springframework.data.domain.Sort.Direction.DESC, "createTime"))
                .limit(20);
        List<Document> ops = ordb.find(q, Document.class, "operation");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document op : ops) {
            Map<String, Object> row = summary(op);
            Map<String, Object> timeline = progress.buildTimeline(op);
            row.put("phase", timeline.get("phase"));
            row.put("phaseLabel", timeline.get("phaseLabel"));
            out.add(row);
        }
        return out;
    }

    public Map<String, Object> progressOf(String token, String operId) {
        Document b = requireBinding(token);
        Document op = findOperation(operId);
        if (op == null) {
            throw new IllegalArgumentException("手术记录不存在");
        }
        if (!b.getString("visitID").equals(op.getString("visitID"))) {
            throw new SecurityException("无权查看该手术");
        }
        Map<String, Object> out = progress.buildTimeline(op);
        out.put("patient", profile(op));
        return out;
    }

    public Document findOperation(String operId) {
        if (operId == null || operId.trim().isEmpty()) return null;
        String id = operId.trim();
        if (id.matches("[0-9a-fA-F]{24}")) {
            Document byOid = ordb.findOne(
                    new Query(Criteria.where("_id").is(new org.bson.types.ObjectId(id))),
                    Document.class,
                    "operation");
            if (byOid != null) return byOid;
        }
        Document byStr = ordb.findOne(
                new Query(Criteria.where("_id").is(id)),
                Document.class,
                "operation");
        if (byStr != null) return byStr;
        return ordb.findOne(
                new Query(Criteria.where("operId").is(id)),
                Document.class,
                "operation");
    }

    /** 分阶段宣教。内容为应用宣教资料，待院方审核，不替代医嘱。 */
    public Map<String, Object> education(String token, String stage) {
        requireBinding(token);
        String wanted = stage == null || stage.isBlank() ? "all" : stage.trim().toLowerCase();
        if (!List.of("preop", "day", "postop", "all").contains(wanted)) {
            throw new IllegalArgumentException("stage 仅支持 preop/day/postop/all");
        }
        List<Map<String, Object>> all = new ArrayList<>();
        all.add(educ("preop-fasting", "preop", "术前禁食禁饮",
                "成人通常术前禁食 8 小时、禁饮 2 小时，清饮料时限以麻醉医生交代为准；如误食误饮请立即告知护士，不要隐瞒。"));
        all.add(educ("preop-medication", "preop", "术前用药",
                "降压、降糖、抗凝等药物是否继续服用差异很大，请按麻醉/手术医生交代执行，不要自行停药或加药。"));
        all.add(educ("preop-items", "preop", "物品与着装",
                "取下义齿、首饰、隐形眼镜和指甲油，穿宽松病员服；贵重物品交家属保管。"));
        all.add(educ("day-waiting", "day", "手术当天",
                "在病房等待接台通知，勿擅自离院；急诊手术可能临时调台，请保持手机畅通。"));
        all.add(educ("day-family", "day", "家属等候",
                "家属请在等候区关注进度更新；预计结束时间可能随手术情况变化，以现场通知为准。"));
        all.add(educ("postop-observation", "postop", "术后观察",
                "术后体位、饮食恢复以医嘱为准；伤口渗血、疼痛加重、发热或呼吸不适请及时呼叫护士。"));
        all.add(educ("postop-pain-activity", "postop", "疼痛与活动",
                "疼痛不必强忍，可告知护士评估；首次下床需陪同，活动量按医护指导逐步增加。"));
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> item : all) {
            if ("all".equals(wanted) || wanted.equals(item.get("stage"))) items.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("stage", wanted);
        return out;
    }

    private Map<String, Object> educ(String id, String stage, String title, String body) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("title", title);
        m.put("body", body);
        m.put("stage", stage);
        m.put("source", "应用宣教资料（待院方审核）");
        m.put("updatedAt", "2026-12-24T00:00:00Z");
        m.put("reviewed", false);
        return m;
    }

    public Map<String, Object> messages(String token) {
        Document b = requireBinding(token);
        List<Map<String, Object>> list = new ArrayList<>();
        List<Document> ops = ordb.find(
                new Query(Criteria.where("visitID").is(b.getString("visitID"))),
                Document.class,
                "operation");
        if (!ops.isEmpty()) {
            Map<String, Object> t = progress.buildTimeline(ops.get(0));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.get("operId"));
            m.put("title", "手术进度提醒");
            String content = "当前状态：" + t.get("phaseLabel");
            if (t.get("planTime") != null) {
                content = content + "，计划时间 " + t.get("planTime");
            }
            m.put("content", content);
            m.put("time", Instant.now().toString());
            list.add(m);
        } else {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", "welcome");
            m.put("title", "绑定成功");
            m.put("content", "已关联您的住院手术信息，有排班或进度变更将在此提醒。");
            m.put("time", Instant.now().toString());
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        return out;
    }

    public Map<String, Object> profile(Document op) {
        Document p = op.get("patient", Document.class);
        Document a = op.get("appliedInfo", Document.class);
        Map<String, Object> m = new LinkedHashMap<>();
        if (p != null) {
            m.put("name", p.getString("name"));
            m.put("sex", p.getString("sex"));
            m.put("strAge", p.getString("strAge"));
        }
        m.put("visitID", op.getString("visitID"));
        if (a != null) {
            m.put("operName", a.getString("nishiOper"));
            m.put("srcDeptName", a.getString("srcDeptName"));
        }
        return m;
    }

    private Map<String, Object> summary(Document op) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("operId", ProgressService.idToString(op.get("_id")));
        m.putAll(profile(op));
        Document schedule = op.get("schedule", Document.class);
        if (schedule != null) {
            m.put("planTime", schedule.get("planTime"));
            m.put("operRoom", schedule.getString("operRoom"));
            m.put("operIndex", schedule.getString("operIndex"));
            m.put("scheduleFlag", schedule.getString("flag"));
        }
        Document applied = op.get("appliedInfo", Document.class);
        if (applied != null) {
            m.put("urgent", "urgent".equals(applied.getString("type")));
        }
        return m;
    }
}
