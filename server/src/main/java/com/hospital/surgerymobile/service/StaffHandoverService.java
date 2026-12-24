package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 交接班（S11）：事项、接收人、确认时间、历史查询。
 * 仅写自有库 staff_handovers / audit_logs，不写 ORDB。
 * 接收人以姓名匹配（当前无 RBAC/人员目录接口），同名风险待院方人员关联规则确认。
 */
@Service
public class StaffHandoverService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int MAX_ITEMS = 50;
    private static final int MAX_TITLE = 200;
    private static final int MAX_TEXT = 1000;
    private static final int MAX_NAME = 50;

    private final MongoTemplate app;
    private final StaffService staffService;

    public StaffHandoverService(MongoTemplate appTemplate, StaffService staffService) {
        this.app = appTemplate;
        this.staffService = staffService;
    }

    /** 创建交接班：校验接收人/事项/长度，写自有库并审计（审计不记事项正文）。 */
    public Map<String, Object> create(String token, Map<String, Object> body) {
        Document session = staffService.requireStaff(token);
        if (body == null) throw new IllegalArgumentException("缺少交接班内容");

        String toStaff = text(body.get("toStaff"));
        if (toStaff == null || toStaff.isBlank()) {
            throw new IllegalArgumentException("接收人不能为空");
        }
        toStaff = toStaff.trim();
        if (toStaff.length() > MAX_NAME) {
            throw new IllegalArgumentException("接收人姓名不能超过 " + MAX_NAME + " 字");
        }

        String shiftDate = text(body.get("shiftDate"));
        if (shiftDate == null || shiftDate.isBlank()) {
            shiftDate = LocalDate.now(ZONE).toString();
        } else {
            shiftDate = shiftDate.trim();
            try {
                LocalDate.parse(shiftDate);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("shiftDate 须为 yyyy-MM-dd");
            }
        }

        String note = text(body.get("note"));
        if (note != null) {
            note = note.trim();
            if (note.length() > MAX_TEXT) {
                throw new IllegalArgumentException("交接说明不能超过 " + MAX_TEXT + " 字");
            }
            if (note.isEmpty()) note = null;
        }

        Object rawItems = body.get("items");
        if (!(rawItems instanceof List) || ((List<?>) rawItems).isEmpty()) {
            throw new IllegalArgumentException("交接事项至少 1 项");
        }
        List<?> rawList = (List<?>) rawItems;
        if (rawList.size() > MAX_ITEMS) {
            throw new IllegalArgumentException("交接事项不能超过 " + MAX_ITEMS + " 项");
        }
        List<Document> items = new ArrayList<>();
        for (Object raw : rawList) {
            if (!(raw instanceof Map)) {
                throw new IllegalArgumentException("交接事项格式不正确");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> item = (Map<String, Object>) raw;
            String title = text(item.get("title"));
            if (title == null || title.isBlank()) {
                throw new IllegalArgumentException("每项交接事项标题不能为空");
            }
            title = title.trim();
            if (title.length() > MAX_TITLE) {
                throw new IllegalArgumentException("事项标题不能超过 " + MAX_TITLE + " 字");
            }
            String detail = text(item.get("detail"));
            if (detail != null) {
                detail = detail.trim();
                if (detail.length() > MAX_TEXT) {
                    throw new IllegalArgumentException("事项详情不能超过 " + MAX_TEXT + " 字");
                }
                if (detail.isEmpty()) detail = null;
            }
            String priority = text(item.get("priority"));
            priority = priority == null || priority.isBlank()
                    ? "normal" : priority.trim().toLowerCase();
            if (!"normal".equals(priority) && !"high".equals(priority)) {
                throw new IllegalArgumentException("priority 仅支持 normal/high");
            }
            String operId = text(item.get("operId"));
            if (operId != null) {
                operId = operId.trim();
                if (operId.length() > 64) {
                    throw new IllegalArgumentException("operId 不合法");
                }
                if (operId.isEmpty()) operId = null;
            }
            items.add(new Document()
                    .append("operId", operId)
                    .append("title", title)
                    .append("detail", detail)
                    .append("priority", priority));
        }

        String fromStaff = staffName(session);
        String id = UUID.randomUUID().toString();
        String now = Instant.now().toString();
        app.getCollection("staff_handovers").insertOne(new Document()
                .append("_id", id)
                .append("id", id)
                .append("fromStaff", fromStaff)
                .append("fromStaffId", session.getString("staffId"))
                .append("toStaff", toStaff)
                .append("shiftDate", shiftDate)
                .append("items", items)
                .append("note", note)
                .append("status", "pending")
                .append("createdAt", now)
                .append("confirmedBy", null)
                .append("confirmedAt", null));
        audit("staff_handover_create", id, session, "pending");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("status", "pending");
        out.put("createdAt", now);
        return out;
    }

    /** 交接班列表：box=in 我收到的 / out 我发出的 / all 两者；上限 50 条倒序。 */
    public Map<String, Object> list(String token, String box) {
        Document session = staffService.requireStaff(token);
        String me = staffName(session);
        String wanted = box == null || box.isBlank() ? "all" : box.trim().toLowerCase();
        if (!List.of("in", "out", "all").contains(wanted)) {
            throw new IllegalArgumentException("box 仅支持 in/out/all");
        }
        Criteria criteria;
        if ("in".equals(wanted)) {
            criteria = Criteria.where("toStaff").is(me);
        } else if ("out".equals(wanted)) {
            criteria = Criteria.where("fromStaff").is(me);
        } else {
            criteria = new Criteria().orOperator(
                    Criteria.where("toStaff").is(me),
                    Criteria.where("fromStaff").is(me));
        }
        List<Document> docs = app.find(new Query(criteria)
                        .with(Sort.by(Sort.Direction.DESC, "createdAt"))
                        .limit(50),
                Document.class, "staff_handovers");
        List<Map<String, Object>> list = new ArrayList<>();
        for (Document d : docs) list.add(view(d));

        long pendingIn = app.count(new Query(Criteria.where("toStaff").is(me)
                        .and("status").is("pending")),
                "staff_handovers");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("pendingInCount", pendingIn);
        return out;
    }

    /** 接收人确认：仅 toStaff 本人可确认，幂等，写确认人/时间并审计。 */
    public Map<String, Object> confirm(String token, String id) {
        Document session = staffService.requireStaff(token);
        if (id == null || id.isBlank()) throw new IllegalArgumentException("缺少交接班 id");
        Document doc = app.findOne(new Query(Criteria.where("id").is(id.trim())),
                Document.class, "staff_handovers");
        if (doc == null) throw new ApiException(404, "交接班记录不存在");
        String me = staffName(session);
        if (!me.equals(doc.getString("toStaff"))) {
            throw new ApiException(403, "仅接收人可确认该交接班");
        }
        if ("confirmed".equals(doc.getString("status"))) {
            return confirmResult(doc.getString("confirmedAt"));
        }
        String now = Instant.now().toString();
        long modified = app.getCollection("staff_handovers").updateOne(
                new Document("id", id.trim()).append("status", "pending"),
                new Document("$set", new Document()
                        .append("status", "confirmed")
                        .append("confirmedBy", me)
                        .append("confirmedAt", now)))
                .getModifiedCount();
        if (modified == 0) {
            // 并发下已被确认：重读后幂等返回
            Document again = app.findOne(new Query(Criteria.where("id").is(id.trim())),
                    Document.class, "staff_handovers");
            return confirmResult(again == null ? now : again.getString("confirmedAt"));
        }
        audit("staff_handover_confirm", id.trim(), session, "confirmed");
        return confirmResult(now);
    }

    private Map<String, Object> confirmResult(String confirmedAt) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("status", "confirmed");
        out.put("confirmedAt", confirmedAt);
        return out;
    }

    private Map<String, Object> view(Document d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getString("id") != null ? d.getString("id") : String.valueOf(d.get("_id")));
        m.put("fromStaff", d.getString("fromStaff"));
        m.put("toStaff", d.getString("toStaff"));
        m.put("shiftDate", d.getString("shiftDate"));
        List<Map<String, Object>> items = new ArrayList<>();
        Object raw = d.get("items");
        if (raw instanceof List) {
            for (Object o : (List<?>) raw) {
                if (o instanceof Document) {
                    Document item = (Document) o;
                    Map<String, Object> im = new LinkedHashMap<>();
                    im.put("operId", item.getString("operId"));
                    im.put("title", item.getString("title"));
                    im.put("detail", item.getString("detail"));
                    im.put("priority", item.getString("priority") != null
                            ? item.getString("priority") : "normal");
                    items.add(im);
                }
            }
        }
        m.put("items", items);
        m.put("note", d.getString("note"));
        m.put("status", d.getString("status"));
        m.put("createdAt", d.getString("createdAt"));
        m.put("confirmedBy", d.getString("confirmedBy"));
        m.put("confirmedAt", d.getString("confirmedAt"));
        return m;
    }

    private void audit(String action, String handoverId, Document session, String status) {
        app.getCollection("audit_logs").insertOne(new Document()
                .append("_id", UUID.randomUUID().toString())
                .append("action", action)
                .append("handoverId", handoverId)
                .append("staffId", session.getString("staffId"))
                .append("staffName", staffName(session))
                .append("status", status)
                .append("createdAt", Instant.now().toString()));
    }

    private String staffName(Document session) {
        String name = session.getString("trueName");
        return name == null || name.isBlank() ? session.getString("staffId") : name;
    }

    private String text(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}
