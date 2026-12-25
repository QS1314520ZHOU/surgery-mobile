package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.hospital.surgerymobile.model.ApiException;

import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

/**
 * 病人端 P2：术前准备（禁食倒计时）、术后提示、结构化进度说明、真实消息流。
 */
@Service
public class PatientFlowService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter MINUTE_FMT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm");

    public static final String PREP_CONTENT_VERSION = "prep-v1";
    public static final String PREP_SOURCE = "应用准备事项（待院方审核发布）";
    public static final String PREP_UPDATED_AT = "2026-12-24T00:00:00Z";
    private static final List<String> CHECK_ITEMS = List.of(
            "身份/腕带核对", "禁食禁饮确认", "过敏史复核",
            "麻醉方式知情", "术前用药确认", "设备与抢救车就绪");

    private final MongoTemplate ordb;
    private final MongoTemplate app;
    private final ProgressService progress;
    private final PatientService patientService;

    public PatientFlowService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                              ProgressService progress,
                              PatientService patientService) {
        this.ordb = ordbTemplate;
        this.app = appTemplate;
        this.progress = progress;
        this.patientService = patientService;
    }

    /** 术前准备包：禁食截止、倒计时、物品清单、当前阶段说明。 */
    public Map<String, Object> prep(String token, String operId) {
        Document binding = patientService.requireBinding(token);
        Document op = patientService.findOperation(operId);
        if (op == null) throw new ApiException(404, "手术记录不存在");
        if (!PatientService.ownsOperation(binding, op)) {
            throw new ApiException(403, "无权查看该手术");
        }

        Map<String, Object> timeline = progress.buildTimeline(op);
        Document schedule = op.get("schedule", Document.class);
        Document applied = op.get("appliedInfo", Document.class);

        Instant planTime = toInstant(schedule == null ? null : schedule.get("planTime"));
        Instant now = Instant.now();

        Map<String, Object> fasting = new LinkedHashMap<>();
        if (planTime != null) {
            // 禁食 8h、禁饮 2h（以医嘱为准，演示按通用规则）
            Instant noFood = planTime.minusSeconds(8 * 3600);
            Instant noWater = planTime.minusSeconds(2 * 3600);
            fasting.put("planTime", planTime.toString());
            fasting.put("noFoodBy", noFood.toString());
            fasting.put("noWaterBy", noWater.toString());
            fasting.put("foodCutoffPassed", !now.isBefore(noFood));
            fasting.put("waterCutoffPassed", !now.isBefore(noWater));
            long minToFood = Math.max(0, (noFood.getEpochSecond() - now.getEpochSecond()) / 60);
            long minToWater = Math.max(0, (noWater.getEpochSecond() - now.getEpochSecond()) / 60);
            fasting.put("minutesUntilNoFood", minToFood);
            fasting.put("minutesUntilNoWater", minToWater);
            fasting.put("hoursUntilNoFood", minToFood / 60);
            fasting.put("minutesRemainNoFood", minToFood % 60);
        }

        Map<String, Object> stage = stageGuidance((String) timeline.get("phase"));

        List<Map<String, Object>> checklist = checklistFor((String) timeline.get("phase"), planTime);

        Map<String, Object> postOp = postOpHints(op);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operId", timeline.get("operId"));
        out.put("phase", timeline.get("phase"));
        out.put("phaseLabel", timeline.get("phaseLabel"));
        out.put("stageTitle", stage.get("title"));
        out.put("stageBody", stage.get("body"));
        out.put("fasting", fasting);
        out.put("checklist", checklist);
        out.put("postOp", postOp);
        out.put("operName", applied == null ? null : applied.getString("nishiOper"));
        out.put("operRoom", schedule == null ? null : schedule.getString("operRoom"));
        out.put("urgent", applied != null && "urgent".equals(applied.getString("type")));
        out.put("patient", patientService.profile(op));
        out.put("source", PREP_SOURCE);
        out.put("updatedAt", PREP_UPDATED_AT);
        out.put("contentVersion", PREP_CONTENT_VERSION);
        out.put("acknowledgedAt", acknowledgedAt(binding.getString("visitID"),
                String.valueOf(timeline.get("operId"))));
        out.put("staffVerifiedAt", staffVerifiedAt(String.valueOf(timeline.get("operId"))));
        // 准备事项闭环：医护最新发布（无发布则空数组，保留上方通用清单）
        Document publication = latestPrepPublication(String.valueOf(timeline.get("operId")));
        out.put("publishedItems", publication == null
                ? List.of() : BusinessLoopService.publicationItems(publication));
        out.put("publishedBy", publication == null ? null : publication.getString("publishedBy"));
        out.put("publishedAt", publication == null ? null : publication.getString("publishedAt"));
        out.put("publishedVersion", publication == null ? null : publication.getInteger("version"));
        String publishedAckAt = publication == null ? null
                : publishedAckAt(binding.getString("visitID"),
                        String.valueOf(timeline.get("operId")),
                        publication.getInteger("version"));
        out.put("publishedAckAt", publishedAckAt);
        out.put("publishedAckStatus", publication == null ? null
                : publishedAckAt == null ? "pending" : "acknowledged");
        return out;
    }

    private Document latestPrepPublication(String operId) {
        List<Document> docs = app.find(new Query(Criteria.where("operId").is(operId))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC,
                                "version", "publishedAt"))
                        .limit(1),
                Document.class, "prep_publications");
        return docs == null || docs.isEmpty() ? null : docs.get(0);
    }

    /** 患者阅读确认：与医护核查分开记录，幂等写入自有库。 */
    public Map<String, Object> ackPrep(String token, Map<String, Object> body) {
        Document binding = patientService.requireBinding(token);
        String operId = body == null || body.get("operId") == null
                ? null : String.valueOf(body.get("operId")).trim();
        String version = body == null || body.get("contentVersion") == null
                ? PREP_CONTENT_VERSION : String.valueOf(body.get("contentVersion")).trim();
        if (operId == null || operId.isBlank()) {
            throw new IllegalArgumentException("缺少 operId");
        }
        if (!PREP_CONTENT_VERSION.equals(version)) {
            throw new IllegalArgumentException("准备事项版本已更新，请刷新后重新确认");
        }
        Document op = patientService.findOperation(operId);
        if (op == null) throw new ApiException(404, "手术记录不存在");
        if (!PatientService.ownsOperation(binding, op)) {
            throw new ApiException(403, "无权确认该手术的准备事项");
        }
        String canonicalOperId = ProgressService.idToString(op.get("_id"));
        // S06 按发布版本记录确认：前端可传 publishedVersion/publicationVersion；
        // 未传则默认确认当前最新发布版本（无发布时为 null，仅记通用清单确认）。
        Integer publicationVersion = parsePublicationVersion(body);
        Document latest = latestPrepPublication(canonicalOperId);
        if (publicationVersion == null && latest != null) {
            publicationVersion = latest.getInteger("version");
        }
        if (publicationVersion != null
                && (latest == null || !publicationVersion.equals(latest.getInteger("version")))) {
            // 确认的不是当前版本：须确有该历史版本才记录，避免伪造版本。
            Document target = app.findOne(new Query(Criteria.where("operId")
                            .is(canonicalOperId)
                            .and("version").is(publicationVersion)),
                    Document.class, "prep_publications");
            if (target == null) {
                throw new IllegalArgumentException("准备事项发布版本不存在，请刷新后重新确认");
            }
        }
        Document filter = new Document("visitID", binding.getString("visitID"))
                .append("operId", canonicalOperId)
                .append("contentVersion", version);
        if (publicationVersion != null) {
            filter.append("publicationVersion", publicationVersion);
        }
        // 唯一索引下并发确认输家 duplicate key，重试收敛到首次确认记录。
        MongoWrites.upsert(app.getCollection("prep_acknowledgements"), filter,
                new Document("$setOnInsert", new Document(filter)
                        .append("ackedAt", Instant.now().toString())));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("publishedVersion", publicationVersion);
        out.put("acknowledgedAt", publicationVersion == null
                ? acknowledgedAt(binding.getString("visitID"), canonicalOperId)
                : publishedAckAt(binding.getString("visitID"), canonicalOperId,
                        publicationVersion));
        return out;
    }

    static Integer parsePublicationVersion(Map<String, Object> body) {
        if (body == null) return null;
        Object raw = body.get("publishedVersion") != null
                ? body.get("publishedVersion") : body.get("publicationVersion");
        if (raw == null || (raw instanceof String && ((String) raw).isBlank())) {
            return null;
        }
        try {
            int v = raw instanceof Number
                    ? ((Number) raw).intValue()
                    : Integer.parseInt(String.valueOf(raw).trim());
            if (v <= 0) throw new NumberFormatException();
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("publishedVersion 不合法");
        }
    }

    private String publishedAckAt(String visitID, String operId, Integer version) {
        if (version == null) return null;
        Document ack = app.findOne(new Query(Criteria.where("visitID").is(visitID)
                        .and("operId").is(operId)
                        .and("publicationVersion").is(version)),
                Document.class, "prep_acknowledgements");
        return ack == null ? null : ack.getString("ackedAt");
    }

    private String acknowledgedAt(String visitID, String operId) {
        Document ack = app.findOne(new Query(Criteria.where("visitID").is(visitID)
                        .and("operId").is(operId)
                        .and("contentVersion").is(PREP_CONTENT_VERSION)),
                Document.class, "prep_acknowledgements");
        return ack == null ? null : ack.getString("ackedAt");
    }

    /** 6 项术前核查全部勾选时，取最晚确认时间作为医护核查完成时间。 */
    private String staffVerifiedAt(String operId) {
        List<Document> checks = app.find(new Query(Criteria.where("operId").is(operId)),
                Document.class, "preop_checks");
        Set<String> done = new HashSet<>();
        String latest = null;
        for (Document c : checks) {
            if (Boolean.TRUE.equals(c.getBoolean("checked"))
                    && CHECK_ITEMS.contains(c.getString("item"))) {
                done.add(c.getString("item"));
                String at = c.getString("updatedAt");
                if (at != null && (latest == null || at.compareTo(latest) > 0)) latest = at;
            }
        }
        return done.size() == CHECK_ITEMS.size() ? latest : null;
    }

    private Map<String, Object> stageGuidance(String phase) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (phase == null ? "pending" : phase) {
            case "pending":
            case "applied":
                m.put("title", "等待排班");
                m.put("body", "手术申请已提交，病房会通知具体日期与台次。请保持手机畅通，暂勿离院。");
                break;
            case "scheduled":
                m.put("title", "已排班 · 术前准备中");
                m.put("body", "请按禁食禁饮时间执行，取下义齿首饰，穿宽松病员服，在病房等待接台。");
                break;
            case "inRoom":
            case "anesStart":
            case "operStart":
                m.put("title", "手术进行中");
                m.put("body", "患者已接入手术间。家属请在等候区等待，节点更新会推送消息。");
                break;
            case "operEnd":
            case "anesEnd":
                m.put("title", "复苏中");
                m.put("body", "手术结束，患者在麻醉恢复室观察。生命体征稳定后返回病房。");
                break;
            case "outRoom":
            case "done":
                m.put("title", "已返回病房");
                m.put("body", "按医嘱去枕平卧、观察伤口。如有疼痛或不适请及时呼叫护士。");
                break;
            case "cancelled":
                m.put("title", "手术已取消");
                m.put("body", "如有疑问请联系病房护士站了解改期安排。");
                break;
            default:
                m.put("title", "状态更新中");
                m.put("body", "进度以手术麻醉系统为准。");
        }
        return m;
    }

    private List<Map<String, Object>> checklistFor(String phase, Instant planTime) {
        List<Map<String, Object>> list = new ArrayList<>();
        boolean pre = phase == null || "pending".equals(phase) || "applied".equals(phase)
                || "scheduled".equals(phase);
        if (pre) {
            list.add(item("1", "确认禁食禁饮", planTime != null ? "计划手术前 8 小时禁食、2 小时禁饮" : "按病房通知执行", true));
            list.add(item("2", "取下活动物品", "义齿、首饰、隐形眼镜、指甲油", false));
            list.add(item("3", "着装", "穿宽松病员服，勿携带贵重物品进手术室", false));
            list.add(item("4", "药物", "降压/降糖/抗凝药是否服用，遵麻醉医生交代", false));
            list.add(item("5", "保持联络", "手机畅通，急诊可能临时调台", false));
        } else if ("inRoom".equals(phase) || "anesStart".equals(phase) || "operStart".equals(phase)
                || "operEnd".equals(phase) || "anesEnd".equals(phase)) {
            list.add(item("1", "家属在等候区", "勿离开医院，关注消息推送", false));
            list.add(item("2", "手术间联络", "如需沟通请通过病房护士", false));
        } else {
            list.add(item("1", "术后体位", "全麻术后去枕平卧，遵医嘱", false));
            list.add(item("2", "饮食", "排气后由流质逐步过渡（以医嘱为准）", false));
            list.add(item("3", "观察", "伤口渗血、疼痛加重、发热及时呼叫护士", false));
        }
        return list;
    }

    private Map<String, Object> item(String id, String title, String detail, boolean critical) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("title", title);
        m.put("detail", detail);
        m.put("critical", critical);
        return m;
    }

    private Map<String, Object> postOpHints(Document op) {
        Map<String, Object> m = new LinkedHashMap<>();
        String operId = ProgressService.idToString(op.get("_id"));
        boolean hasZhenTong = false;
        String method = null;
        if (operId != null && operId.matches("[0-9a-fA-F]{24}")) {
            Document rx = ordb.findOne(
                    new Query(Criteria.where("operId").is(operId)),
                    Document.class,
                    "shuHouZhenTongPeiFang");
            if (rx != null) {
                Object list = rx.get("zhenTongMethodList");
                if (list instanceof List && !((List<?>) list).isEmpty()) {
                    hasZhenTong = true;
                    Object first = ((List<?>) list).get(0);
                    if (first instanceof Document) {
                        method = ((Document) first).getString("name");
                        if (method == null) method = ((Document) first).getString("zhenTongMethod");
                    } else if (first != null) {
                        method = String.valueOf(first);
                    }
                }
            }
        }
        m.put("hasAnalgesiaPump", hasZhenTong);
        m.put("analgesiaMethod", method);
        m.put("tips", List.of(
                "术后去枕平卧（全麻）6 小时，按护士指导翻身",
                "镇痛泵/伤口疼痛及时呼叫护士，勿强忍",
                "首次下床需陪同，防跌倒"
        ));
        return m;
    }

    /**
     * 消息流：由手术状态确定性生成（同一状态刷新 ID 不变），
     * 已读状态存自有库 patient_message_reads。未排班不生成排班通知。
     */
    public Map<String, Object> richMessages(String token) {
        Document binding = patientService.requireBinding(token);
        String visitID = binding.getString("visitID");
        List<Document> ops = PatientService.filterOwned(binding, ordb.find(
                new Query(Criteria.where("visitID").is(visitID))
                        .with(org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "createTime"))
                        .limit(5),
                Document.class,
                "operation"));

        List<Map<String, Object>> timelines = progress.buildTimelines(ops);
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            Document op = ops.get(i);
            Map<String, Object> timeline = timelines.get(i);
            Document schedule = op.get("schedule", Document.class);
            Document applied = op.get("appliedInfo", Document.class);
            String operId = (String) timeline.get("operId");
            String phase = (String) timeline.get("phase");
            String label = (String) timeline.get("phaseLabel");
            String operName = applied == null ? null : applied.getString("nishiOper");
            Instant createdAt = toInstant(op.get("createTime"));
            Instant planTime = toInstant(timeline.get("planTime"));
            boolean scheduled = planTime != null
                    && !"pending".equals(phase) && !"applied".equals(phase)
                    && !"cancelled".equals(phase);

            if (scheduled) {
                list.add(msg(operId + "-schedule-" + planTime.getEpochSecond(), "schedule",
                        "手术排班通知",
                        build("已为您安排：", operName,
                                schedule == null ? null : roomText(schedule),
                                fmt(timeline.get("planTime"))),
                        createdAt != null ? createdAt : planTime, operId));
            }
            if ("cancelled".equals(phase)) {
                list.add(msg(operId + "-progress-cancelled", "progress",
                        "手术已取消",
                        build(operName, "如有疑问请联系病房护士站了解改期安排"),
                        createdAt != null ? createdAt : planTime, operId));
            } else if (!"pending".equals(phase) && !"applied".equals(phase)) {
                list.add(msg(operId + "-progress-" + phase, "progress",
                        "进度更新 · " + label,
                        build("当前状态：", label,
                                timeline.get("estimatedEndTime") == null ? null
                                        : "预计结束 " + fmt(timeline.get("estimatedEndTime"))),
                        latestNodeTime(timeline, planTime != null ? planTime : createdAt), operId));
            }
            if ("done".equals(phase) || "outRoom".equals(phase)) {
                list.add(msg(operId + "-postop", "postop",
                        "术后提醒",
                        "患者已返回病房。注意体位与伤口观察，疼痛请及时呼叫护士。",
                        nodeTime(timeline, "outRoom",
                                nodeTime(timeline, "operEnd", createdAt)), operId));
            }
            if (applied != null && "urgent".equals(applied.getString("type"))) {
                list.add(msg(operId + "-urgent", "urgent",
                        "急诊手术标识",
                        "该手术为急诊通道，时间可能临时调整，请保持手机畅通。",
                        createdAt != null ? createdAt : planTime, operId));
            }
        }
        if (list.isEmpty()) {
            list.add(msg("welcome-" + visitID, "info", "绑定成功",
                    "已关联住院手术信息，排班与进度变更将在此提醒。",
                    toInstant(binding.getString("createdAt")), null));
        }
        list.sort((a, b) -> String.valueOf(b.get("time")).compareTo(String.valueOf(a.get("time"))));

        // 已读/回执只查本批消息 id，不拉该患者全部历史记录
        List<String> messageIds = new ArrayList<>();
        for (Map<String, Object> m : list) messageIds.add(String.valueOf(m.get("id")));
        Set<String> readIds = new HashSet<>();
        Query readsQuery = new Query(new Criteria().andOperator(
                Criteria.where("visitID").is(visitID),
                Criteria.where("messageId").in(messageIds)));
        readsQuery.fields().include("messageId");
        List<Document> reads = messageIds.isEmpty() ? List.of()
                : app.find(readsQuery, Document.class, "patient_message_reads");
        if (reads != null) {
            for (Document r : reads) {
                if (r.getString("messageId") != null) readIds.add(r.getString("messageId"));
            }
        }
        Map<String, String> ackedAtById = new LinkedHashMap<>();
        Query acksQuery = new Query(new Criteria().andOperator(
                Criteria.where("visitID").is(visitID),
                Criteria.where("messageId").in(messageIds)));
        acksQuery.fields().include("messageId", "ackedAt");
        List<Document> acks = messageIds.isEmpty() ? List.of()
                : app.find(acksQuery, Document.class, "patient_message_acks");
        if (acks != null) {
            for (Document a : acks) {
                if (a.getString("messageId") != null) {
                    ackedAtById.put(a.getString("messageId"), a.getString("ackedAt"));
                }
            }
        }
        int unread = 0;
        for (Map<String, Object> m : list) {
            String ackedAt = ackedAtById.get(String.valueOf(m.get("id")));
            m.put("ackedAt", ackedAt);
            boolean read = readIds.contains(String.valueOf(m.get("id"))) || ackedAt != null;
            m.put("read", read);
            if (!read) unread++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("unreadCount", unread);
        return out;
    }

    /** 标记已读：visitID+messageId 唯一，幂等。 */
    public Map<String, Object> markMessageRead(String token, String messageId) {
        Document binding = patientService.requireBinding(token);
        if (messageId == null || messageId.isBlank()) {
            throw new IllegalArgumentException("缺少消息 id");
        }
        Document filter = new Document("visitID", binding.getString("visitID"))
                .append("messageId", messageId.trim());
        MongoWrites.upsert(app.getCollection("patient_message_reads"), filter,
                new Document("$setOnInsert", new Document(filter)
                        .append("readAt", Instant.now().toString())));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    /**
     * 变更提醒确认回执：visitID+messageId 唯一，幂等（保留首次 ackedAt），
     * 同时标记已读。排班消息 needAck=true，确认后前端展示 ackedAt。
     */
    public Map<String, Object> ackMessage(String token, String messageId) {
        Document binding = patientService.requireBinding(token);
        if (messageId == null || messageId.isBlank()) {
            throw new IllegalArgumentException("缺少消息 id");
        }
        String visitID = binding.getString("visitID");
        String id = messageId.trim();
        Document filter = new Document("visitID", visitID).append("messageId", id);
        Document existing = app.findOne(new Query(Criteria.where("visitID").is(visitID)
                        .and("messageId").is(id)),
                Document.class, "patient_message_acks");
        String ackedAt;
        if (existing != null && existing.getString("ackedAt") != null) {
            ackedAt = existing.getString("ackedAt");
        } else {
            ackedAt = Instant.now().toString();
            // 并发确认：只有真正插入回执的一方写审计，输家回读首次 ackedAt。
            boolean inserted = MongoWrites.upserted(MongoWrites.upsert(
                    app.getCollection("patient_message_acks"), filter,
                    new Document("$setOnInsert", new Document(filter)
                            .append("ackedAt", ackedAt))));
            Document stored = app.findOne(new Query(Criteria.where("visitID").is(visitID)
                            .and("messageId").is(id)),
                    Document.class, "patient_message_acks");
            if (stored != null && stored.getString("ackedAt") != null) {
                ackedAt = stored.getString("ackedAt");
            }
            if (inserted) {
                app.getCollection("audit_logs").insertOne(new Document()
                        .append("_id", java.util.UUID.randomUUID().toString())
                        .append("action", "patient_message_ack")
                        .append("visitID", visitID)
                        .append("messageId", id)
                        .append("createdAt", ackedAt));
            }
        }
        MongoWrites.upsert(app.getCollection("patient_message_reads"), filter,
                new Document("$setOnInsert", new Document(filter)
                        .append("readAt", ackedAt)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("ackedAt", ackedAt);
        return out;
    }

    @SuppressWarnings("unchecked")
    private Instant nodeTime(Map<String, Object> timeline, String nodeId, Instant fallback) {
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) timeline.get("nodes");
        if (nodes != null) {
            for (Map<String, Object> n : nodes) {
                if (nodeId.equals(n.get("id")) && n.get("time") != null) {
                    Instant t = toInstant(n.get("time"));
                    if (t != null) return t;
                }
            }
        }
        return fallback;
    }

    @SuppressWarnings("unchecked")
    private Instant latestNodeTime(Map<String, Object> timeline, Instant fallback) {
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) timeline.get("nodes");
        Instant latest = null;
        if (nodes != null) {
            for (Map<String, Object> n : nodes) {
                if (Boolean.TRUE.equals(n.get("done")) && n.get("time") != null) {
                    Instant t = toInstant(n.get("time"));
                    if (t != null && (latest == null || t.isAfter(latest))) latest = t;
                }
            }
        }
        return latest != null ? latest : fallback;
    }

    private String roomText(Document schedule) {
        String room = schedule.getString("operRoom");
        String idx = schedule.getString("operIndex");
        StringBuilder sb = new StringBuilder("手术间 ");
        sb.append(room == null ? "—" : room);
        if (idx != null && !idx.isBlank()) sb.append(" 台次 ").append(idx);
        return sb.toString();
    }

    private Map<String, Object> msg(String id, String type, String title, String content,
                                    Instant time, String operId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("type", type);
        m.put("title", title);
        m.put("content", content);
        m.put("time", time != null ? time.toString() : null);
        m.put("read", false);
        m.put("needAck", "schedule".equals(type));
        m.put("ackedAt", null);
        m.put("operId", operId);
        return m;
    }

    private String build(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isBlank()) continue;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(p);
        }
        return sb.toString();
    }

    private String fmt(Object iso) {
        if (iso == null) return null;
        try {
            Instant i = Instant.parse(String.valueOf(iso));
            return LocalDateTime.ofInstant(i, ZONE).format(MINUTE_FMT);
        } catch (Exception e) {
            return String.valueOf(iso);
        }
    }

    private Instant toInstant(Object value) {
        if (value == null) return null;
        if (value instanceof Instant) return (Instant) value;
        if (value instanceof java.util.Date) return ((java.util.Date) value).toInstant();
        if (value instanceof String) {
            String s = ((String) value).trim();
            if (s.isEmpty()) return null;
            try {
                return Instant.parse(s);
            } catch (Exception e) {
                try {
                    return LocalDateTime.parse(s.replace(' ', 'T')).atZone(ZONE).toInstant();
                } catch (Exception e2) {
                    return null;
                }
            }
        }
        return null;
    }
}
