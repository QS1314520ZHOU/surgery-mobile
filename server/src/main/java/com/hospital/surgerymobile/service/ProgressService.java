package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 将 operation.status / operFlowTimePojo / schedule.flag 映射为病人端进度时间轴。
 * 状态源均来自现有麻醉系统，不新造状态。
 */
@Service
public class ProgressService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final MongoTemplate ordb;

    public ProgressService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate) {
        this.ordb = ordbTemplate;
    }

    /** 构建单台手术进度时间轴。 */
    public Map<String, Object> buildTimeline(Document op) {
        String operId = idToString(op.get("_id"));
        Document flow = new Document();
        if (operId != null && operId.matches("[0-9a-fA-F]{24}")) {
            Document found = ordb.findOne(
                    new Query(Criteria.where("pid").is(operId)),
                    Document.class,
                    "operFlowTimePojo");
            if (found != null) {
                flow = found;
            }
        }
        return buildTimeline(op, flow);
    }

    /**
     * 批量构建时间轴：operFlowTimePojo 一次 $in 查询（按 500 分片），
     * 避免列表场景逐台 findOne 的 N+1。返回与入参同序、同长。
     */
    public List<Map<String, Object>> buildTimelines(List<Document> ops) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (ops == null || ops.isEmpty()) return out;
        List<String> pids = new ArrayList<>();
        for (Document op : ops) {
            String operId = idToString(op.get("_id"));
            if (operId != null && operId.matches("[0-9a-fA-F]{24}")
                    && !pids.contains(operId)) {
                pids.add(operId);
            }
        }
        Map<String, Document> flowByPid = new HashMap<>();
        for (int from = 0; from < pids.size(); from += 500) {
            List<String> chunk = pids.subList(from, Math.min(from + 500, pids.size()));
            Query q = new Query(Criteria.where("pid").in(chunk));
            q.fields().include("pid", "maZuiKaiShiTime", "shouShuKaiShiTime",
                    "shouShuJieShuTime", "maZuiJieShuTime");
            List<Document> docs = ordb.find(q, Document.class, "operFlowTimePojo");
            if (docs != null) {
                for (Document d : docs) {
                    if (d.getString("pid") != null) {
                        flowByPid.putIfAbsent(d.getString("pid"), d);
                    }
                }
            }
        }
        for (Document op : ops) {
            Document flow = flowByPid.get(idToString(op.get("_id")));
            out.add(buildTimeline(op, flow == null ? new Document() : flow));
        }
        return out;
    }

    private Map<String, Object> buildTimeline(Document op, Document flow) {
        Document status = doc(op.get("status"));
        Document schedule = doc(op.get("schedule"));
        String operId = idToString(op.get("_id"));

        String scheduleFlag = str(schedule.get("flag"));
        String statusFlag = str(status.get("flag"));

        List<Map<String, Object>> nodes = new ArrayList<>();
        nodes.add(node("scheduled", "已排班", timeOr(schedule.get("planTime")),
                "已安排".equals(scheduleFlag) || "已完成".equals(scheduleFlag)
                        || "shuHou".equals(statusFlag) || "inRoom".equals(statusFlag)));
        nodes.add(node("inRoom", "入手术室", firstTime(status.get("inRoomTime"), flow.get("maZuiKaiShiTime")),
                status.get("inRoomTime") != null || "inRoom".equals(statusFlag) || "shuHou".equals(statusFlag)));
        nodes.add(node("anesStart", "麻醉开始", firstTime(status.get("mazuiStartTime"), flow.get("maZuiKaiShiTime")),
                status.get("mazuiStartTime") != null || flow.get("maZuiKaiShiTime") != null || "shuHou".equals(statusFlag)));
        nodes.add(node("operStart", "手术开始", firstTime(status.get("operStartTime"), flow.get("shouShuKaiShiTime")),
                status.get("operStartTime") != null || flow.get("shouShuKaiShiTime") != null || "shuHou".equals(statusFlag)));
        nodes.add(node("operEnd", "手术结束", firstTime(status.get("operEndTime"), flow.get("shouShuJieShuTime")),
                status.get("operEndTime") != null || flow.get("shouShuJieShuTime") != null || "shuHou".equals(statusFlag)));
        nodes.add(node("anesEnd", "麻醉结束", firstTime(status.get("mazuiEndTime"), flow.get("maZuiJieShuTime")),
                status.get("mazuiEndTime") != null || flow.get("maZuiJieShuTime") != null || "shuHou".equals(statusFlag)));
        nodes.add(node("outRoom", "返回病房", firstTime(status.get("outRoomTime"), null),
                "shuHou".equals(statusFlag) && status.get("outRoomTime") != null));

        String phase = currentPhase(statusFlag, scheduleFlag, nodes);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("operId", operId);
        result.put("phase", phase);
        result.put("phaseLabel", phaseLabel(phase));
        result.put("nodes", nodes);
        result.put("planTime", iso(schedule.get("planTime")));
        result.put("operRoom", str(schedule.get("operRoom")));
        result.put("operIndex", str(schedule.get("operIndex")));
        result.put("estimatedEndTime", estimateEnd(op, flow));
        Document applied = doc(op.get("appliedInfo"));
        result.put("urgent", "urgent".equals(str(applied.get("type"))));
        return result;
    }

    private String estimateEnd(Document op, Document flow) {
        Document schedule = doc(op.get("schedule"));
        Instant start = toInstant(schedule.get("planTime"));
        if (start == null) {
            start = toInstant(flow.get("maZuiKaiShiTime"));
        }
        if (start == null) {
            return null;
        }
        long minutes = 120;
        Document applied = doc(op.get("appliedInfo"));
        Object d = applied.get("operAtionDurAtion");
        if (d instanceof String) {
            try {
                minutes = Long.parseLong(((String) d).trim());
            } catch (NumberFormatException ignored) {
                minutes = 120;
            }
        }
        return start.plusSeconds(minutes * 60).toString();
    }

    private String currentPhase(String statusFlag, String scheduleFlag, List<Map<String, Object>> nodes) {
        if ("applied".equals(statusFlag)) return "applied";
        if ("shuHou".equals(statusFlag)) return "done";
        if ("inRoom".equals(statusFlag)) return "inRoom";
        if ("scheduled".equals(statusFlag) || "已安排".equals(scheduleFlag)) return "scheduled";
        if ("未安排".equals(scheduleFlag)) return "pending";
        if ("已取消".equals(scheduleFlag)) return "cancelled";
        String last = "pending";
        for (Map<String, Object> n : nodes) {
            if (Boolean.TRUE.equals(n.get("done"))) {
                last = (String) n.get("id");
            }
        }
        return last;
    }

    private String phaseLabel(String phase) {
        if ("pending".equals(phase)) return "待排班";
        if ("applied".equals(phase)) return "已申请";
        if ("scheduled".equals(phase)) return "已排班";
        if ("inRoom".equals(phase)) return "进行中";
        if ("operStart".equals(phase)) return "手术中";
        if ("operEnd".equals(phase)) return "手术结束";
        if ("anesEnd".equals(phase)) return "复苏中";
        if ("outRoom".equals(phase)) return "返回病房";
        if ("done".equals(phase)) return "已完成";
        if ("cancelled".equals(phase)) return "已取消";
        return phase;
    }

    private Map<String, Object> node(String id, String label, String time, boolean done) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("id", id);
        n.put("label", label);
        n.put("time", time);
        n.put("done", done);
        return n;
    }

    private String firstTime(Object a, Object b) {
        String t = iso(a);
        return t != null ? t : iso(b);
    }

    private String timeOr(Object a) {
        return iso(a);
    }

    private String iso(Object value) {
        Instant i = toInstant(value);
        return i == null ? null : i.toString();
    }

    /** 已完成/术后阶段判定（随访任务与术后访视共用）。 */
    public static boolean isPostopPhase(String phase) {
        return "done".equals(phase) || "outRoom".equals(phase)
                || "anesEnd".equals(phase) || "operEnd".equals(phase);
    }

    public static Instant toInstantValue(Object value) {
        return toInstant(value);
    }

    private static final DateTimeFormatter DISPLAY_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /**
     * 后端拼接展示文本（消息正文/摘要草稿等前端无法再格式化的字符串）专用：
     * 按 Asia/Shanghai 输出 yyyy-MM-dd HH:mm，禁止把 ISO UTC 原文
     * （如 2026-11-25T23:00:00Z）直接拼给用户看——那会比本地时间少 8 小时。
     * 机器可解析字段仍返回 ISO 带时区，不走本方法。
     * 无法解析的非空值原样保留，null 返回 null。
     */
    public static String displayTime(Object value) {
        if (value == null) return null;
        Instant instant = toInstant(value);
        if (instant != null) {
            return java.time.LocalDateTime.ofInstant(instant, ZONE).format(DISPLAY_FMT);
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Instant toInstant(Object value) {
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
                    return java.time.LocalDateTime.parse(s.replace(' ', 'T')).atZone(ZONE).toInstant();
                } catch (Exception e2) {
                    return null;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Document doc(Object o) {
        if (o instanceof Document) return (Document) o;
        if (o instanceof Map) return new Document((Map<String, Object>) o);
        return new Document();
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    public static String idToString(Object id) {
        if (id == null) return null;
        if (id instanceof org.bson.types.ObjectId) {
            return ((org.bson.types.ObjectId) id).toHexString();
        }
        if (id instanceof Document) {
            return ((Document) id).toJson();
        }
        return String.valueOf(id);
    }

    /** 近 N 天按日手术量（医护端看板）。 */
    public List<Map<String, Object>> dailyVolume(int days) {
        Instant from = LocalDate.now(ZONE).minusDays(days - 1L).atStartOfDay(ZONE).toInstant();
        List<Document> rows = ordb.getCollection("operation").aggregate(List.of(
                new Document("$match", new Document("createTime", new Document("$gte", java.util.Date.from(from)))),
                new Document("$group", new Document("_id", new Document("$dateToString",
                                new Document("format", "%Y-%m-%d").append("date", "$createTime")
                                        .append("timezone", "Asia/Shanghai")))
                        .append("n", new Document("$sum", 1))),
                new Document("$sort", new Document("_id", 1))
        )).into(new ArrayList<>());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", r.getString("_id"));
            m.put("count", r.getInteger("n"));
            out.add(m);
        }
        return out;
    }
}
