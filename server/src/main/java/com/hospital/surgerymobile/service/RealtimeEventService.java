package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 消息实时联动（轮询方案）：基于自有库时间戳聚合本人相关事件，
 * 前端以 serverTime 作为下次 since 增量轮询（建议 15-30 秒）。
 * WebSocket/SSE 长连接待院内网关确认后再升级，事件结构保持兼容。
 * 只读 ORDB（患者手术归属）+ 自有库，不写任何库。
 */
@Service
public class RealtimeEventService {

    static final int MAX_EVENTS = 50;
    private static final long DAY_MS = 24L * 3600 * 1000;
    private static final long MAX_WINDOW_MS = 7 * DAY_MS;
    static final String POLL_NOTE =
            "轮询方案：以 serverTime 为下次 since 增量拉取；WebSocket/SSE 待院内网关确认";

    private final MongoTemplate ordb;
    private final MongoTemplate app;
    private final PatientService patientService;
    private final StaffService staffService;
    private final PatientFlowService flow;
    private final StaffExtrasService extras;

    public RealtimeEventService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, @Qualifier("appTemplate") MongoTemplate appTemplate,
                                PatientService patientService, StaffService staffService,
                                PatientFlowService flow, StaffExtrasService extras) {
        this.ordb = ordbTemplate;
        this.app = appTemplate;
        this.patientService = patientService;
        this.staffService = staffService;
        this.flow = flow;
        this.extras = extras;
    }

    /** since 解析：缺失/非法默认近 24h；未来时间截到 now；窗口最长 7 天。 */
    static Instant parseSince(Long sinceMillis, Instant now) {
        if (sinceMillis == null || sinceMillis <= 0) {
            return now.minusMillis(DAY_MS);
        }
        Instant since = Instant.ofEpochMilli(sinceMillis);
        if (since.isAfter(now)) return now;
        Instant floor = now.minusMillis(MAX_WINDOW_MS);
        return since.isBefore(floor) ? floor : since;
    }

    /** 患者事件：留言回复、准备发布、问卷审核、未读消息与确认回执。 */
    public Map<String, Object> patientEvents(String token, Long sinceMillis) {
        Document binding = patientService.requireBinding(token);
        String visitID = binding.getString("visitID");
        Instant now = Instant.now();
        Instant since = parseSince(sinceMillis, now);
        String sinceIso = since.toString();
        List<Map<String, Object>> events = new ArrayList<>();

        for (Document d : find("consult_messages", Criteria.where("visitID").is(visitID)
                .and("status").is("replied").and("repliedAt").gt(sinceIso))) {
            if (!PatientService.ownsRecord(binding, d)) continue;
            events.add(event("consult_reply", "咨询留言已回复",
                    d.getString("repliedAt"), d.getString("operId"), d.getString("id")));
        }

        for (Document d : find("consult_messages", Criteria.where("visitID").is(visitID)
                .and("transferStatus").is("transferred")
                .and("transferredAt").gt(sinceIso))) {
            if (!PatientService.ownsRecord(binding, d)) continue;
            if (d.getString("transferredAt") == null) continue;
            events.add(event("consult_transfer", "咨询留言已转人工处理",
                    d.getString("transferredAt"), d.getString("operId"),
                    d.getString("id")));
        }

        List<String> operIds = patientOperIds(binding);
        if (!operIds.isEmpty()) {
            for (Document d : find("prep_publications",
                    Criteria.where("operId").in(operIds)
                            .and("publishedAt").gt(sinceIso))) {
                events.add(event("prep_published", "医护发布了新的准备事项",
                        d.getString("publishedAt"), d.getString("operId"),
                        String.valueOf(d.get("_id"))));
            }
        }

        for (Document d : find("preop_questionnaires",
                Criteria.where("visitID").is(visitID)
                        .and("reviewedAt").gt(sinceIso))) {
            if (!PatientService.ownsRecord(binding, d)) continue;
            String status = d.getString("reviewStatus");
            events.add(event("questionnaire_review",
                    "need_more".equals(status)
                            ? "术前问卷需补充，请查看医护留言"
                            : "术前问卷已审核",
                    d.getString("reviewedAt"), d.getString("operId"),
                    String.valueOf(d.get("_id"))));
        }

        for (Document d : find("patient_message_acks",
                Criteria.where("visitID").is(visitID)
                        .and("ackedAt").gt(sinceIso))) {
            events.add(event("message", "变更提醒确认回执已记录",
                    d.getString("ackedAt"), null, d.getString("messageId")));
        }

        Map<String, Object> messages = flow.richMessages(token);
        Object unread = messages.get("unreadCount");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) messages.get("list");
        if (list != null) {
            for (Map<String, Object> m : list) {
                if (Boolean.TRUE.equals(m.get("read"))) continue;
                Instant t = parseInstant(m.get("time"));
                if (t == null || !t.isAfter(since) || t.isAfter(now)) continue;
                events.add(event("message",
                        String.valueOf(m.getOrDefault("title", "新消息")),
                        t.toString(),
                        m.get("operId") == null ? null : String.valueOf(m.get("operId")),
                        String.valueOf(m.get("id"))));
            }
        }

        Map<String, Object> out = base(now, since, events);
        out.put("unreadCount", unread == null ? 0 : unread);
        return out;
    }

    /** 医护事件：新咨询、交接、质控、待办状态变化（与本人相关）。 */
    public Map<String, Object> staffEvents(String token, Long sinceMillis) {
        Document session = staffService.requireStaff(token);
        String me = session.getString("trueName");
        String myId = session.getString("staffId");
        Instant now = Instant.now();
        Instant since = parseSince(sinceMillis, now);
        String sinceIso = since.toString();
        List<Map<String, Object>> events = new ArrayList<>();

        for (Document d : find("consult_messages",
                Criteria.where("createdAt").gt(sinceIso))) {
            boolean pending = "pending".equals(d.getString("status"));
            events.add(event("consult",
                    pending ? "新的咨询留言待回复" : "新的咨询留言",
                    d.getString("createdAt"), d.getString("operId"),
                    d.getString("id")));
        }

        for (Document d : find("consult_messages",
                Criteria.where("transferStatus").is("transferred")
                        .and("transferredAt").gt(sinceIso))) {
            if (d.getString("transferredAt") == null) continue;
            events.add(event("consult", "咨询留言已转人工，待人工处理",
                    d.getString("transferredAt"), d.getString("operId"),
                    d.getString("id")));
        }
        for (Document d : find("consult_messages",
                Criteria.where("transferStatus").is("resolved")
                        .and("transferResolvedAt").gt(sinceIso))) {
            if (d.getString("transferResolvedAt") == null) continue;
            events.add(event("consult", "咨询留言转人工已办结",
                    d.getString("transferResolvedAt"), d.getString("operId"),
                    d.getString("id")));
        }

        Criteria receiver = StaffHandoverService.receiverCriteria(me, myId);
        for (Document d : find("staff_handovers", new Criteria().andOperator(
                receiver, Criteria.where("createdAt").gt(sinceIso)))) {
            events.add(event("handover", "收到新的交接班",
                    d.getString("createdAt"), null, d.getString("id")));
        }
        for (Document d : find("staff_handovers", new Criteria().andOperator(
                StaffHandoverService.senderCriteria(me, myId),
                Criteria.where("confirmedAt").gt(sinceIso)))) {
            events.add(event("handover", "交接班已被确认接收",
                    d.getString("confirmedAt"), null, d.getString("id")));
        }

        for (Document d : find("quality_issues",
                Criteria.where("assignee").is(me)
                        .and("createdAt").gt(sinceIso))) {
            events.add(event("quality", "新的质控整改问题指派给你",
                    d.getString("createdAt"), null, d.getString("id")));
        }
        for (Document d : find("quality_issues",
                Criteria.where("createdBy").is(me)
                        .and("rectifiedAt").gt(sinceIso))) {
            events.add(event("quality", "质控问题已提交整改，待复核",
                    d.getString("rectifiedAt"), null, d.getString("id")));
        }
        for (Document d : find("quality_issues",
                Criteria.where("assignee").is(me)
                        .and("reviewedAt").gt(sinceIso))) {
            events.add(event("quality",
                    "closed".equals(d.getString("status"))
                            ? "质控整改已复核关闭" : "质控整改被退回",
                    d.getString("reviewedAt"), null, d.getString("id")));
        }

        Criteria taskMine = new Criteria().orOperator(
                Criteria.where("assignee").is(me),
                Criteria.where("transferredFrom").is(me),
                Criteria.where("claimedBy").is(me));
        for (Document d : find("staff_task_processes", new Criteria().andOperator(
                taskMine, Criteria.where("updatedAt").gt(sinceIso)))) {
            String status = d.getString("status");
            String title = "processed".equals(status) ? "待办已处理"
                    : "processing".equals(status) ? "待办已被认领"
                    : me.equals(d.getString("assignee")) ? "有待办转交给你"
                    : "待办状态有更新";
            events.add(event("task", title, d.getString("updatedAt"), null,
                    d.getString("taskId")));
        }

        Map<String, Object> out = base(now, since, events);
        Object pending = extras.notifications(token).get("pendingCount");
        out.put("pendingCount", pending == null ? 0 : pending);
        return out;
    }

    private Map<String, Object> base(Instant now, Instant since,
                                     List<Map<String, Object>> events) {
        List<Map<String, Object>> sorted = sortAndLimit(events);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("serverTime", now.toEpochMilli());
        out.put("serverTimeIso", now.toString());
        out.put("since", since.toEpochMilli());
        out.put("events", sorted);
        out.put("total", sorted.size());
        out.put("pollNote", POLL_NOTE);
        return out;
    }

    /** 事件按 time 倒序，上限 50 条；同 id+type 去重保留最新。 */
    static List<Map<String, Object>> sortAndLimit(List<Map<String, Object>> events) {
        Map<String, Map<String, Object>> dedup = new LinkedHashMap<>();
        for (Map<String, Object> e : events) {
            String key = e.get("type") + "|" + e.get("refId") + "|" + e.get("time");
            dedup.putIfAbsent(key, e);
        }
        List<Map<String, Object>> list = new ArrayList<>(dedup.values());
        list.sort(Comparator.comparing(
                (Map<String, Object> e) -> String.valueOf(e.get("time"))).reversed());
        return list.size() > MAX_EVENTS
                ? new ArrayList<>(list.subList(0, MAX_EVENTS)) : list;
    }

    static Map<String, Object> event(String type, String title, String time,
                                     String operId, String refId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("title", title);
        m.put("time", time);
        if (operId != null) m.put("operId", operId);
        m.put("refId", refId);
        return m;
    }

    private List<Document> find(String collection, Criteria criteria) {
        List<Document> docs = app.find(new Query(criteria).limit(100),
                Document.class, collection);
        return docs == null ? List.of() : docs;
    }

    private List<String> patientOperIds(Document binding) {
        List<Document> ops = PatientService.filterOwned(binding, ordb.find(
                new Query(Criteria.where("visitID").is(binding.getString("visitID")))
                        .with(Sort.by(Sort.Direction.DESC, "createTime")).limit(20),
                Document.class, "operation"));
        List<String> ids = new ArrayList<>();
        if (ops != null) {
            for (Document op : ops) {
                String id = ProgressService.idToString(op.get("_id"));
                if (id != null) ids.add(id);
            }
        }
        return ids;
    }

    private static Instant parseInstant(Object value) {
        if (value == null) return null;
        if (value instanceof Instant) return (Instant) value;
        if (value instanceof java.util.Date) {
            return ((java.util.Date) value).toInstant();
        }
        try {
            return Instant.parse(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }
}
