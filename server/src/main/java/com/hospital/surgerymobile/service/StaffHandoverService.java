package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.hospital.surgerymobile.model.ApiException;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.beans.factory.annotation.Autowired;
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
 * 接收人以姓名或工号（toStaffId）匹配，同名风险待院方人员关联规则确认；
 * 支持逐项确认，全部确认后整单自动 confirmed。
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
    private final PlatformNotifyService platforms;

    @Autowired
    public StaffHandoverService(@Qualifier("appTemplate") MongoTemplate appTemplate, StaffService staffService,
                                PlatformNotifyService platforms) {
        this.app = appTemplate;
        this.staffService = staffService;
        this.platforms = platforms;
    }

    /** 单测构造：不接平台推送。 */
    StaffHandoverService(@Qualifier("appTemplate") MongoTemplate appTemplate, StaffService staffService) {
        this(appTemplate, staffService, null);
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
        String toStaffId = text(body.get("toStaffId"));
        if (toStaffId != null) {
            toStaffId = toStaffId.trim();
            if (toStaffId.length() > 64) {
                throw new IllegalArgumentException("toStaffId 不合法");
            }
            if (toStaffId.isEmpty()) toStaffId = null;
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
                    .append("priority", priority)
                    .append("confirmedBy", null)
                    .append("confirmedAt", null));
        }

        String fromStaff = staffName(session);
        // idempotencyKey：重复创建只落一条，不重复审计/推送接收人。
        String idemKey = MongoWrites.idempotencyKey(body);
        String id = idemKey == null ? UUID.randomUUID().toString()
                : MongoWrites.deterministicId("staff_handover",
                        session.getString("staffId"), idemKey);
        String now = Instant.now().toString();
        Document doc = new Document()
                .append("_id", id)
                .append("id", id)
                .append("fromStaff", fromStaff)
                .append("fromStaffId", session.getString("staffId"))
                .append("toStaff", toStaff)
                .append("toStaffId", toStaffId)
                .append("shiftDate", shiftDate)
                .append("items", items)
                .append("note", note)
                .append("status", "pending")
                .append("createdAt", now)
                .append("confirmedBy", null)
                .append("confirmedAt", null);
        if (idemKey != null) doc.append("idempotencyKey", idemKey);
        if (!MongoWrites.insertIdempotent(
                app.getCollection("staff_handovers"), doc)) {
            Document existing = app.findOne(
                    new Query(Criteria.where("_id").is(id)),
                    Document.class, "staff_handovers");
            Map<String, Object> dup = new LinkedHashMap<>();
            dup.put("id", id);
            dup.put("status", existing == null ? "pending"
                    : existing.getString("status"));
            dup.put("createdAt", existing == null ? now
                    : existing.getString("createdAt"));
            dup.put("duplicated", true);
            return dup;
        }
        audit("staff_handover_create", id, session, "pending");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("status", "pending");
        out.put("createdAt", now);
        out.put("duplicated", false);
        // 企业微信/钉钉推送接收人：已绑定任一平台才发，未配置/未绑定 skipped，
        // 失败只记 platform_send_logs，不影响交接创建。推送不含事项正文与患者信息。
        if (platforms != null && toStaffId != null) {
            try {
                out.put("platformNotify", platforms.notifyStaffAny(toStaffId,
                        "交接班待确认",
                        fromStaff + " 向您交接 " + items.size()
                                + " 项事项（" + shiftDate + "），请及时确认。",
                        platforms.detailUrl("/handover")));
            } catch (Exception ignored) {
                // 推送异常不阻断交接创建。
            }
        }
        return out;
    }

    /** 交接班列表：box=in 我收到的 / out 我发出的 / all 两者；上限 50 条倒序。 */
    public Map<String, Object> list(String token, String box) {
        Document session = staffService.requireStaff(token);
        String me = staffName(session);
        String myId = session.getString("staffId");
        String wanted = box == null || box.isBlank() ? "all" : box.trim().toLowerCase();
        if (!List.of("in", "out", "all").contains(wanted)) {
            throw new IllegalArgumentException("box 仅支持 in/out/all");
        }
        Criteria criteria;
        if ("in".equals(wanted)) {
            criteria = receiverCriteria(me, myId);
        } else if ("out".equals(wanted)) {
            criteria = senderCriteria(me, myId);
        } else {
            criteria = new Criteria().orOperator(
                    receiverCriteria(me, myId),
                    senderCriteria(me, myId));
        }
        List<Document> docs = app.find(new Query(criteria)
                        .with(Sort.by(Sort.Direction.DESC, "createdAt"))
                        .limit(50),
                Document.class, "staff_handovers");
        List<Map<String, Object>> list = new ArrayList<>();
        for (Document d : docs) list.add(view(d));

        long pendingIn = app.count(new Query(new Criteria().andOperator(
                        receiverCriteria(me, myId),
                        Criteria.where("status").is("pending"))),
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
        if (!isReceiver(doc, me, session.getString("staffId"))) {
            throw new ApiException(403, "仅接收人可确认该交接班");
        }
        if ("confirmed".equals(doc.getString("status"))) {
            return confirmResult(doc.getString("confirmedAt"));
        }
        String now = Instant.now().toString();
        // 整单确认视为全部逐项确认：arrayFilters 只补未确认事项，
        // 不用读到的 items 快照整组覆盖（并发逐项确认的时间不被改写）。
        long modified = MongoWrites.modified(
                app.getCollection("staff_handovers").updateOne(
                        new Document("id", id.trim()).append("status", "pending"),
                        new Document("$set", new Document()
                                .append("status", "confirmed")
                                .append("confirmedBy", me)
                                .append("confirmedAt", now)
                                .append("items.$[u].confirmedBy", me)
                                .append("items.$[u].confirmedAt", now)),
                        new com.mongodb.client.model.UpdateOptions()
                                .arrayFilters(List.of(
                                        new Document("u.confirmedAt", null)))));
        if (modified == 0) {
            // 并发下已被确认：重读后幂等返回
            Document again = app.findOne(new Query(Criteria.where("id").is(id.trim())),
                    Document.class, "staff_handovers");
            return confirmResult(again == null ? now : again.getString("confirmedAt"));
        }
        audit("staff_handover_confirm", id.trim(), session, "confirmed");
        return confirmResult(now);
    }

    /**
     * 逐项确认：仅接收人（姓名或工号匹配），单项幂等；
     * 全部事项确认后整单 status 自动置 confirmed。
     */
    public Map<String, Object> confirmItem(String token, String id, int index) {
        Document session = staffService.requireStaff(token);
        if (id == null || id.isBlank()) throw new IllegalArgumentException("缺少交接班 id");
        Document doc = app.findOne(new Query(Criteria.where("id").is(id.trim())),
                Document.class, "staff_handovers");
        if (doc == null) throw new ApiException(404, "交接班记录不存在");
        String me = staffName(session);
        if (!isReceiver(doc, me, session.getString("staffId"))) {
            throw new ApiException(403, "仅接收人可确认该交接班");
        }
        List<Document> items = itemDocs(doc);
        if (index < 0 || index >= items.size()) {
            throw new IllegalArgumentException("事项序号不合法");
        }
        Document item = items.get(index);
        String itemConfirmedAt = item.getString("confirmedAt");
        boolean already = itemConfirmedAt != null;
        String now = Instant.now().toString();
        if (!already) {
            // 定位更新单项（CAS：该项仍未确认才生效），不再整组 items
            // 读-改-写——并发确认不同事项互不覆盖，同一事项只有一方审计。
            long modified = MongoWrites.modified(
                    app.getCollection("staff_handovers").updateOne(
                            new Document("id", id.trim())
                                    .append("items." + index + ".confirmedAt", null),
                            new Document("$set", new Document()
                                    .append("items." + index + ".confirmedBy", me)
                                    .append("items." + index + ".confirmedAt", now))));
            if (modified == 0) {
                // 并发下该项已被确认：回读后按幂等返回，不重复审计。
                Document again = app.findOne(
                        new Query(Criteria.where("id").is(id.trim())),
                        Document.class, "staff_handovers");
                if (again != null) {
                    doc = again;
                    items = itemDocs(doc);
                    if (index < items.size()) {
                        item = items.get(index);
                        itemConfirmedAt = item.getString("confirmedAt");
                    }
                }
                already = true;
            } else {
                item.append("confirmedBy", me).append("confirmedAt", now);
                itemConfirmedAt = now;
            }
        }
        long confirmedCount = items.stream()
                .filter(i -> i.getString("confirmedAt") != null).count();
        boolean allConfirmed = confirmedCount == items.size();
        String status = doc.getString("status");
        String confirmedAt = doc.getString("confirmedAt");
        if (allConfirmed && !"confirmed".equals(status)) {
            // 全部确认后整单 CAS 置 confirmed（与整单确认并发时只有一方生效）。
            long modified = MongoWrites.modified(
                    app.getCollection("staff_handovers").updateOne(
                            new Document("id", id.trim())
                                    .append("status", "pending"),
                            new Document("$set", new Document()
                                    .append("status", "confirmed")
                                    .append("confirmedBy", me)
                                    .append("confirmedAt", now))));
            if (modified > 0) {
                status = "confirmed";
                confirmedAt = now;
            } else {
                Document again = app.findOne(
                        new Query(Criteria.where("id").is(id.trim())),
                        Document.class, "staff_handovers");
                if (again != null) {
                    status = again.getString("status");
                    confirmedAt = again.getString("confirmedAt");
                }
            }
        }
        if (!already) {
            audit("staff_handover_item_confirm", id.trim(), session,
                    allConfirmed ? "confirmed" : "pending");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("id", id.trim());
        out.put("index", index);
        out.put("itemConfirmedBy", item.getString("confirmedBy"));
        out.put("itemConfirmedAt", itemConfirmedAt);
        out.put("confirmedItemCount", confirmedCount);
        out.put("itemCount", items.size());
        out.put("status", status);
        out.put("confirmedAt", confirmedAt);
        return out;
    }

    /**
     * 接收人匹配：记录带 toStaffId 时只认工号（同名他人不得确认）；
     * 无 toStaffId 的旧记录才退回姓名匹配。
     */
    static boolean isReceiver(Document doc, String me, String myId) {
        String toStaffId = doc.getString("toStaffId");
        if (toStaffId != null && !toStaffId.isBlank()) {
            return myId != null && myId.equals(toStaffId);
        }
        return me != null && me.equals(doc.getString("toStaff"));
    }

    /** 接收人查询条件（与 isReceiver 同口径，供列表/待办/事件共用）。 */
    static Criteria receiverCriteria(String me, String myId) {
        return partyCriteria("toStaff", "toStaffId", me, myId);
    }

    /** 发出人查询条件：带 fromStaffId 只认工号，旧记录退回姓名。 */
    static Criteria senderCriteria(String me, String myId) {
        return partyCriteria("fromStaff", "fromStaffId", me, myId);
    }

    private static Criteria partyCriteria(String nameField, String idField,
                                          String me, String myId) {
        Criteria byNameLegacy = new Criteria().andOperator(
                Criteria.where(nameField).is(me),
                new Criteria().orOperator(
                        Criteria.where(idField).exists(false),
                        Criteria.where(idField).is(null),
                        Criteria.where(idField).is("")));
        if (myId == null || myId.isBlank()) return byNameLegacy;
        return new Criteria().orOperator(
                Criteria.where(idField).is(myId), byNameLegacy);
    }

    /** 事项 Document 列表（兼容旧数据缺 confirmedBy/confirmedAt，Map 形态转 Document）。 */
    static List<Document> itemDocs(Document doc) {
        List<Document> items = new ArrayList<>();
        Object raw = doc.get("items");
        if (raw instanceof List) {
            for (Object o : (List<?>) raw) {
                if (o instanceof Document) {
                    items.add(new Document((Document) o));
                } else if (o instanceof Map) {
                    Document d = new Document();
                    ((Map<?, ?>) o).forEach((k, v) -> d.append(String.valueOf(k), v));
                    items.add(d);
                }
            }
        }
        return items;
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
        m.put("toStaffId", d.getString("toStaffId"));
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
                    im.put("confirmedBy", item.getString("confirmedBy"));
                    im.put("confirmedAt", item.getString("confirmedAt"));
                    items.add(im);
                }
            }
        }
        m.put("items", items);
        m.put("itemCount", items.size());
        m.put("confirmedItemCount", items.stream()
                .filter(i -> i.get("confirmedAt") != null).count());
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
