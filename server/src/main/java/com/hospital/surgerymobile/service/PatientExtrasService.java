package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.hospital.surgerymobile.model.ApiException;

import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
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
    private final WechatService wechat;

    @Autowired
    public PatientExtrasService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                                PatientService patientService, ProgressService progress,
                                PatientFlowService flow, WechatService wechat) {
        this.ordb = ordbTemplate;
        this.app = appTemplate;
        this.patientService = patientService;
        this.progress = progress;
        this.flow = flow;
        this.wechat = wechat;
    }

    /** 单测/旧构造兼容。 */
    public PatientExtrasService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                                PatientService patientService, ProgressService progress,
                                PatientFlowService flow) {
        this(ordbTemplate, appTemplate, patientService, progress, flow, null);
    }

    /** 术前访视摘要：麻醉单关键项 + 术前检验。 */
    public Map<String, Object> consult(String token, String operId) {
        Document b = patientService.requireBinding(token);
        Document op = patientService.findOperation(operId);
        if (op == null) throw new ApiException(404, "手术记录不存在");
        if (!PatientService.ownsOperation(b, op)) {
            throw new ApiException(403, "无权查看");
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
        if (op == null) throw new ApiException(404, "手术记录不存在");
        if (!PatientService.ownsOperation(b, op)) {
            throw new ApiException(403, "无权查看");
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
        if (op == null) throw new ApiException(404, "手术记录不存在");
        if (!PatientService.ownsOperation(b, op)) {
            throw new ApiException(403, "无权为该手术提交随访");
        }
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        String idempotencyKey = MongoWrites.idempotencyKey(body);
        if (idempotencyKey != null) {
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
                .append("patientID", b.getString("patientID"))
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
                // 带幂等键时确定性 _id + 唯一索引 (visitID,idempotencyKey)：
                // 上面的预查挡顺序重复，这里挡并发重复（输家回读已有记录）。
                .append("_id", idempotencyKey == null
                        ? UUID.randomUUID().toString()
                        : MongoWrites.deterministicId("patient_survey",
                                b.getString("visitID"), idempotencyKey));
        if (idempotencyKey != null) {
            doc.append("idempotencyKey", idempotencyKey);
        }
        if (!MongoWrites.insertIdempotent(
                app.getCollection("patient_surveys"), doc)) {
            Document existing = app.findOne(new Query(Criteria.where("visitID")
                            .is(b.getString("visitID"))
                            .and("idempotencyKey").is(idempotencyKey)),
                    Document.class, "patient_surveys");
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("ok", true);
            dup.put("id", existing == null ? doc.getString("_id")
                    : existing.getString("_id"));
            dup.put("duplicated", true);
            dup.put("thanks", "已收到，祝早日康复");
            return dup;
        }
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
        List<Document> list = PatientService.filterOwnedRecords(b, app.find(
                new Query(Criteria.where("visitID").is(b.getString("visitID")))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "submittedAt"))
                        .limit(100),
                Document.class,
                "patient_surveys"));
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

    /** 家属分享访问异常：携带业务错误码（404 不存在 / 410 已撤销或过期）。 */
    public static class ShareAccessException extends RuntimeException {
        private final int code;
        public ShareAccessException(int code, String message) {
            super(message);
            this.code = code;
        }
        public int getCode() { return code; }
    }

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * 创建家属授权（P07）：分享 token 不可猜测，写自有库 family_shares 并审计。
     * scope=progress 仅进度；progress_waiting 进度+等候提示。有效期默认 72 小时，限制 1-720。
     */
    public Map<String, Object> createFamilyShare(String token, Map<String, Object> body) {
        Document b = patientService.requireBinding(token);
        if (body == null) throw new IllegalArgumentException("缺少授权内容");
        String operId = body.get("operId") == null ? null : String.valueOf(body.get("operId")).trim();
        if (operId == null || operId.isBlank()) throw new IllegalArgumentException("请选择要授权的手术");
        Document op = patientService.findOperation(operId);
        if (op == null) throw new ApiException(404, "手术记录不存在");
        if (!PatientService.ownsOperation(b, op)) {
            throw new ApiException(403, "无权为该手术创建家属授权");
        }
        String scope = body.get("scope") == null ? "progress_waiting"
                : String.valueOf(body.get("scope")).trim();
        if (!"progress".equals(scope) && !"progress_waiting".equals(scope)) {
            throw new IllegalArgumentException("scope 仅支持 progress / progress_waiting");
        }
        long hours = 72;
        Object rawHours = body.get("expiresInHours");
        if (rawHours != null) {
            try {
                hours = rawHours instanceof Number
                        ? ((Number) rawHours).longValue()
                        : Long.parseLong(String.valueOf(rawHours).trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("expiresInHours 须为整数小时");
            }
            if (hours < 1 || hours > 720) {
                throw new IllegalArgumentException("授权有效期须在 1-720 小时之间");
            }
        }
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        String shareToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        Instant now = Instant.now();
        String expiresAt = now.plusSeconds(hours * 3600).toString();
        // idempotencyKey：重复创建返回同一授权，不再多发有效分享链接。
        String idemKey = MongoWrites.idempotencyKey(body);
        String docId = idemKey == null ? UUID.randomUUID().toString()
                : MongoWrites.deterministicId("family_share",
                        b.getString("visitID") + "/" + canonicalOperId, idemKey);
        Document doc = new Document()
                .append("_id", docId)
                .append("shareToken", shareToken)
                .append("visitID", b.getString("visitID"))
                .append("patientID", b.getString("patientID"))
                .append("operId", canonicalOperId)
                .append("scope", scope)
                .append("expiresAt", expiresAt)
                .append("revokedAt", null)
                .append("createdAt", now.toString());
        if (idemKey != null) doc.append("idempotencyKey", idemKey);
        if (!MongoWrites.insertIdempotent(
                app.getCollection("family_shares"), doc)) {
            Document existing = app.findOne(
                    new Query(Criteria.where("_id").is(docId)),
                    Document.class, "family_shares");
            if (existing == null) {
                throw new IllegalArgumentException("家属授权创建冲突，请重试");
            }
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("shareToken", existing.getString("shareToken"));
            dup.put("operId", existing.getString("operId"));
            dup.put("scope", existing.getString("scope"));
            dup.put("expiresAt", existing.getString("expiresAt"));
            dup.put("status", shareStatus(existing));
            dup.put("duplicated", true);
            return dup;
        }
        audit("family_share_create", b.getString("visitID"), canonicalOperId, scope, expiresAt);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("shareToken", shareToken);
        out.put("operId", canonicalOperId);
        out.put("scope", scope);
        out.put("expiresAt", expiresAt);
        out.put("status", "active");
        out.put("duplicated", false);
        return out;
    }

    /** 我的家属授权列表（仅当前患者）。 */
    public Map<String, Object> familyShares(String token) {
        Document b = patientService.requireBinding(token);
        List<Document> docs = PatientService.filterOwnedRecords(b, app.find(
                new Query(Criteria.where("visitID").is(b.getString("visitID")))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "createdAt"))
                        .limit(100),
                Document.class, "family_shares"));
        List<Map<String, Object>> list = new ArrayList<>();
        for (Document d : docs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("shareToken", d.getString("shareToken"));
            m.put("operId", d.getString("operId"));
            m.put("scope", d.getString("scope"));
            m.put("expiresAt", d.getString("expiresAt"));
            m.put("createdAt", d.getString("createdAt"));
            m.put("status", shareStatus(d));
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        return out;
    }

    /** 撤销家属授权：仅自己的，幂等，审计（不记录 shareToken 明文）。 */
    public Map<String, Object> revokeFamilyShare(String token, String shareToken) {
        Document b = patientService.requireBinding(token);
        if (shareToken == null || shareToken.isBlank()) {
            throw new IllegalArgumentException("缺少分享 token");
        }
        Document share = app.findOne(new Query(Criteria.where("shareToken").is(shareToken.trim())
                        .and("visitID").is(b.getString("visitID"))),
                Document.class, "family_shares");
        if (share == null || !PatientService.ownsRecord(b, share)) {
            throw new ShareAccessException(404, "授权不存在或无权撤销");
        }
        if (share.getString("revokedAt") == null) {
            String now = Instant.now().toString();
            // CAS：仍未撤销且属于本人时才撤销；并发撤销只有一方写审计，
            // revokedAt 保留首次撤销时间。
            long modified = MongoWrites.modified(
                    app.getCollection("family_shares").updateOne(
                            new Document("shareToken", shareToken.trim())
                                    .append("visitID", b.getString("visitID"))
                                    .append("revokedAt", null),
                            new Document("$set", new Document("revokedAt", now))));
            if (modified > 0) {
                audit("family_share_revoke", b.getString("visitID"),
                        share.getString("operId"), share.getString("scope"),
                        share.getString("expiresAt"));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("status", "revoked");
        return out;
    }

    private String shareStatus(Document d) {
        if (d.getString("revokedAt") != null) return "revoked";
        Instant expires = ProgressService.toInstantValue(d.getString("expiresAt"));
        if (expires != null && !expires.isAfter(Instant.now())) return "expired";
        return "active";
    }

    private void audit(String action, String visitID, String operId, String scope, String expiresAt) {
        app.getCollection("audit_logs").insertOne(new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("action", action)
                .append("visitID", visitID)
                .append("operId", operId)
                .append("scope", scope)
                .append("expiresAt", expiresAt)
                .append("createdAt", Instant.now().toString()));
    }

    /**
     * 家属凭分享 token 查看脱敏进度（免患者 token）。
     * 字段白名单：不返回诊断、住院号、身份证、完整姓名、文书。
     * scope=progress 不返回等候提示类字段。
     */
    public Map<String, Object> familyView(String shareToken) {
        if (shareToken == null || shareToken.isBlank()) {
            throw new ShareAccessException(404, "分享链接无效");
        }
        Document share = app.findOne(
                new Query(Criteria.where("shareToken").is(shareToken.trim())),
                Document.class, "family_shares");
        if (share == null) throw new ShareAccessException(404, "分享链接无效");
        if (share.getString("revokedAt") != null) {
            throw new ShareAccessException(410, "该授权已被患者撤销");
        }
        Instant expires = ProgressService.toInstantValue(share.getString("expiresAt"));
        if (expires == null || !expires.isAfter(Instant.now())) {
            throw new ShareAccessException(410, "该授权已过期");
        }
        Document op = patientService.findOperation(share.getString("operId"));
        if (op == null || !PatientService.ownsOperation(share, op)) {
            throw new ShareAccessException(404, "手术记录不存在");
        }
        Map<String, Object> t = progress.buildTimeline(op);
        Document patient = op.get("patient", Document.class);
        Document applied = op.get("appliedInfo", Document.class);
        String scope = share.getString("scope") == null ? "progress_waiting" : share.getString("scope");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("patientNameMasked", maskName(patient == null ? "" : patient.getString("name")));
        out.put("operId", ProgressService.idToString(op.get("_id")));
        out.put("surgeryName", applied == null ? null : applied.getString("nishiOper"));
        out.put("phaseLabel", t.get("phaseLabel"));
        out.put("roomName", t.get("operRoom"));
        out.put("planTime", t.get("planTime"));
        out.put("estimatedEndTime", t.get("estimatedEndTime"));
        out.put("updatedAt", Instant.now().toString());
        out.put("scope", scope);
        out.put("expiresAt", share.getString("expiresAt"));
        List<Map<String, Object>> nodes = new ArrayList<>();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> raw = (List<Map<String, Object>>) t.get("nodes");
        if (raw != null) {
            for (Map<String, Object> n : raw) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("label", n.get("label"));
                m.put("time", n.get("time"));
                m.put("done", n.get("done"));
                nodes.add(m);
            }
        }
        out.put("nodes", nodes);
        if ("progress_waiting".equals(scope)) {
            out.put("waitingTip", waitingTip(String.valueOf(t.get("phaseLabel"))));
        }
        return out;
    }

    private String waitingTip(String phaseLabel) {
        if ("已完成".equals(phaseLabel) || "返回病房".equals(phaseLabel)) {
            return "手术已结束，请按病房通知探视，术后注意事项以医护交代为准。";
        }
        if ("进行中".equals(phaseLabel) || "手术中".equals(phaseLabel) || "复苏中".equals(phaseLabel)) {
            return "请在等候区耐心等候，预计结束时间可能随手术情况变化，以现场通知为准。";
        }
        return "尚未进入手术室，请保持手机畅通，排班可能因急诊临时调整。";
    }

    /**
     * 术后随访任务（P08）：基于已完成/术后手术生成，
     * dueAt = 计划时间 + 3 天（应用规则，待院方确认）。
     */
    public Map<String, Object> surveyTasks(String token) {
        Document b = patientService.requireBinding(token);
        List<Document> ops = PatientService.filterOwned(b, ordb.find(
                new Query(Criteria.where("visitID").is(b.getString("visitID")))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "createTime"))
                        .limit(20),
                Document.class, "operation"));
        Map<String, String> submittedByOper = new HashMap<>();
        Query surveyQuery = new Query(
                Criteria.where("visitID").is(b.getString("visitID"))).limit(200);
        surveyQuery.fields().include("operId", "submittedAt", "createdAt");
        for (Document d : app.find(surveyQuery,
                Document.class, "patient_surveys")) {
            String operId = d.getString("operId");
            String at = d.getString("submittedAt") != null
                    ? d.getString("submittedAt") : d.getString("createdAt");
            if (operId != null && at != null) {
                submittedByOper.merge(operId, at,
                        (a, c) -> a.compareTo(c) >= 0 ? a : c);
            }
        }
        List<Map<String, Object>> timelines = progress.buildTimelines(ops);
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            Document op = ops.get(i);
            Map<String, Object> t = timelines.get(i);
            if (!ProgressService.isPostopPhase(String.valueOf(t.get("phase")))) continue;
            String operId = ProgressService.idToString(op.get("_id"));
            Document applied = op.get("appliedInfo", Document.class);
            Instant plan = ProgressService.toInstantValue(t.get("planTime"));
            if (plan == null) plan = ProgressService.toInstantValue(op.get("createTime"));
            String submittedAt = submittedByOper.get(operId);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("operId", operId);
            m.put("surgeryName", applied == null ? null : applied.getString("nishiOper"));
            m.put("planTime", plan == null ? null : plan.toString());
            m.put("status", submittedAt == null ? "pending" : "submitted");
            m.put("dueAt", plan == null ? null : plan.plusSeconds(3L * 24 * 3600).toString());
            m.put("submittedAt", submittedAt);
            list.add(m);
        }
        list.sort(Comparator.comparing(
                m -> m.get("planTime") == null ? "" : String.valueOf(m.get("planTime")),
                Comparator.reverseOrder()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("dueRule", "术后随访截止时间为计划手术时间后 3 天");
        return out;
    }

    /** 解绑：先校验 token 有效，写审计（不记录 token 明文），再删本地会话。 */
    public Map<String, Object> unbind(String token) {
        Document b = patientService.requireBinding(token);
        // 先删会话再审计：并发解绑只有真正删掉会话的一方写审计/失效微信绑定。
        long deleted = MongoWrites.deleted(
                app.getCollection("bindings").deleteMany(
                        new Document("token", token)));
        if (deleted == 0) {
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("ok", true);
            dup.put("duplicated", true);
            return dup;
        }
        app.getCollection("audit_logs").insertOne(new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("action", "patient_unbind")
                .append("visitID", b.getString("visitID"))
                .append("createdAt", Instant.now().toString()));
        // 解绑同步失效微信绑定，避免解绑后仍可微信免密登录。
        if (wechat != null) wechat.unbindPatient(b.getString("visitID"));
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
        // 只计数不拉文档（原全量加载 operation 仅为 size）
        out.put("surgeryCount", ordb.count(
                new Query(Criteria.where("visitID").is(b.getString("visitID"))),
                "operation"));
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
