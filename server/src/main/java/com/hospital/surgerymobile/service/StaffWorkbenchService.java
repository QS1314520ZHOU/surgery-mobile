package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 医护端 P2：今日工作台、结构化文书字段。 */
@Service
public class StaffWorkbenchService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final MongoTemplate ordb;
    private final ProgressService progress;
    private final StaffService staffService;
    private final PatientService patientService;

    public StaffWorkbenchService(@Qualifier("ordbTemplate") MongoTemplate ordbTemplate, ProgressService progress,
                                 StaffService staffService, PatientService patientService) {
        this.ordb = ordbTemplate;
        this.progress = progress;
        this.staffService = staffService;
        this.patientService = patientService;
    }

    /** 今日工作台：台次进度、急诊、我的关注。 */
    public Map<String, Object> today(String token) {
        staffService.requireStaff(token);
        Map<String, Object> schedule = staffService.schedule(token, null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) schedule.get("list");

        int total = list.size();
        int done = 0;
        int inProgress = 0;
        int urgent = 0;
        int pending = 0;
        for (Map<String, Object> row : list) {
            String phase = String.valueOf(row.get("phaseLabel"));
            if ("已完成".equals(phase)) done++;
            else if ("进行中".equals(phase)) inProgress++;
            else pending++;
            if (Boolean.TRUE.equals(row.get("urgent"))) urgent++;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", schedule.get("date"));
        out.put("total", total);
        out.put("done", done);
        out.put("inProgress", inProgress);
        out.put("pending", pending);
        out.put("urgent", urgent);
        out.put("completionRate", total == 0 ? 0 : Math.round(done * 100.0 / total));
        out.put("next", nextUp(list, done, inProgress));
        out.put("list", list);

        // 近 7 天急诊占比（辅助质控）
        out.put("urgentRate7d", urgentRate7d());
        return out;
    }

    private Map<String, Object> nextUp(List<Map<String, Object>> list, int done, int inProgress) {
        // 未完成的第一台
        for (Map<String, Object> row : list) {
            String phase = String.valueOf(row.get("phaseLabel"));
            if (!"已完成".equals(phase)) {
                Map<String, Object> n = new LinkedHashMap<>();
                n.put("operId", row.get("operId"));
                n.put("name", row.get("name"));
                n.put("operName", row.get("operName"));
                n.put("operRoom", row.get("operRoom"));
                n.put("planTime", row.get("planTime"));
                n.put("phaseLabel", phase);
                n.put("urgent", row.get("urgent"));
                return n;
            }
        }
        return null;
    }

    private Map<String, Object> urgentRate7d() {
        long from = LocalDate.now(ZONE).minusDays(7).atStartOfDay(ZONE).toInstant().getEpochSecond();
        long total = ordb.count(new Query(Criteria.where("createTime")
                .gte(java.util.Date.from(java.time.Instant.ofEpochSecond(from)))), "operation");
        long urg = ordb.count(new Query(Criteria.where("createTime")
                .gte(java.util.Date.from(java.time.Instant.ofEpochSecond(from)))
                .and("appliedInfo.type").is("urgent")), "operation");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", total);
        m.put("urgent", urg);
        m.put("rate", total == 0 ? 0 : Math.round(urg * 100.0 / total));
        return m;
    }

    /**
     * 结构化文书：按类型抽取展示字段（不再直接甩原始 JSON）。
     */
    public Map<String, Object> structuredDocument(String token, String operId, String type) {
        staffService.requireStaff(token);
        Map<String, Object> raw = staffService.document(token, operId, type);
        @SuppressWarnings("unchecked")
        Document data = (Document) raw.get("data");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.put("operId", operId);
        out.put("found", Boolean.TRUE.equals(raw.get("found")));
        out.put("title", docTitle(type));
        // S04 来源与更新时间：取文书真实时间字段，缺失如实 null 不推断。
        out.put("source", raw.get("source"));
        out.put("updatedAt", raw.get("updatedAt"));
        out.put("updatedAtField", raw.get("updatedAtField"));
        out.put("createdAt", raw.get("createdAt"));
        if (data == null) {
            out.put("sections", List.of());
            return out;
        }
        out.put("sections", sectionsFor(type, data));
        return out;
    }

    /** 文书更新时间候选字段（按优先级）；四类文书一致。 */
    static final List<String> DOC_UPDATED_FIELDS = List.of(
            "updateTime", "updatedAt", "lastEditTime", "modifyTime",
            "editTime", "lastModifiedTime");
    static final List<String> DOC_CREATED_FIELDS = List.of(
            "createTime", "createdAt", "insertTime");

    /** 返回 {updatedAt, updatedAtField, createdAt}；无真实字段时均为 null。 */
    static Map<String, Object> documentTimes(Document doc) {
        Map<String, Object> out = new LinkedHashMap<>();
        String[] updated = firstTimeField(doc, DOC_UPDATED_FIELDS);
        String[] created = firstTimeField(doc, DOC_CREATED_FIELDS);
        // 只有创建时间时以创建时间作为更新时间展示并注明字段，避免误读为编辑时间。
        if (updated == null) updated = created;
        out.put("updatedAt", updated == null ? null : updated[1]);
        out.put("updatedAtField", updated == null ? null : updated[0]);
        out.put("createdAt", created == null ? null : created[1]);
        return out;
    }

    private static String[] firstTimeField(Document doc, List<String> fields) {
        if (doc == null) return null;
        for (String field : fields) {
            String formatted = formatDocTime(doc.get(field));
            if (formatted != null) return new String[]{field, formatted};
        }
        return null;
    }

    /** Date/Instant/ISO/本地时间字符串/epoch 秒或毫秒统一为 ISO；无法解析的非空字符串原样保留。 */
    static String formatDocTime(Object value) {
        if (value == null) return null;
        if (value instanceof Number) {
            long n = ((Number) value).longValue();
            if (n <= 0) return null;
            long millis = n < 100_000_000_000L ? n * 1000L : n;
            return java.time.Instant.ofEpochMilli(millis).toString();
        }
        java.time.Instant instant = ProgressService.toInstantValue(value);
        if (instant != null) return instant.toString();
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private String docTitle(String type) {
        switch (type) {
            case "mazuiDan": return "麻醉记录单";
            case "shuQianDan": return "术前访视/评估";
            case "fuSuDan": return "麻醉复苏记录";
            case "shuHouZhenTongPeiFang": return "术后镇痛处方";
            default: return type;
        }
    }

    private List<Map<String, Object>> sectionsFor(String type, Document d) {
        List<Map<String, Object>> sections = new ArrayList<>();
        if ("mazuiDan".equals(type)) {
            sections.add(section("基本信息", List.of(
                    row("麻醉号", d.getString("mazuiHao")),
                    row("ASA 分级", d.getString("asa")),
                    row("麻醉方式", d.getString("mazuiMethod")),
                    row("体位", d.getString("bodyPosition")),
                    row("术前禁食", d.getString("shuQianJinShi")),
                    row("麻醉效果", d.getString("mazuiXiaoGuo"))
            )));
            sections.add(section("手术", List.of(
                    row("已施手术", d.getString("yishishoushu")),
                    row("术后诊断", d.getString("shuhouzhenduan"))
            )));
            Document io = d.get("chuRuLiang", Document.class);
            if (io != null) {
                sections.add(section("出入量", List.of(
                        row("总入量", io.getString("zongShuRuLiang")),
                        row("总出量", io.getString("zongChuLiang")),
                        row("晶体液", io.getString("jingTiYe")),
                        row("输血量", io.getString("zongShuXueLiang"))
                )));
            }
            sections.add(section("人员", List.of(
                    row("麻醉医生1", shortId(d.getString("mazuiDoc1"))),
                    row("麻醉医生2", shortId(d.getString("mazuiDoc2"))),
                    row("手术医生", shortId(d.getString("operDoctor1"))),
                    row("巡回护士", shortId(d.getString("circuitNurse1")))
            )));
        } else if ("shuQianDan".equals(type)) {
            Document lis = d.get("shuQianLisData", Document.class);
            List<Map<String, Object>> rows = new ArrayList<>();
            if (lis != null) {
                Document dataDoc = lis.get("data", Document.class);
                if (dataDoc != null) {
                    for (String k : dataDoc.keySet()) {
                        Object v = dataDoc.get(k);
                        if (v instanceof Document) {
                            Document vd = (Document) v;
                            String val = vd.getString("value");
                            if (val == null) val = vd.getString("text");
                            if (val == null) val = vd.getString("result");
                            if (val != null && !val.isBlank()) rows.add(row(k, val));
                        } else if (v != null && !(v instanceof Document)) {
                            rows.add(row(k, String.valueOf(v)));
                        }
                    }
                }
            }
            if (rows.isEmpty()) rows.add(row("说明", "术前检验数据未结构化展示，请在 PC 端查看完整术前单"));
            sections.add(section("术前检验摘要", rows));
        } else if ("fuSuDan".equals(type)) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (String k : d.keySet()) {
                if (k.startsWith("_") || k.equals("operId") || k.equals("flag")
                        || k.equals("_class") || k.equals("lastEditTime") || k.equals("syncToMySQLTime")
                        || isSensitiveKey(k)) {
                    continue;
                }
                Object v = d.get(k);
                if (v == null || v instanceof Document || v instanceof List) continue;
                rows.add(row(k, String.valueOf(v)));
            }
            if (rows.isEmpty()) rows.add(row("说明", "复苏单字段较少，详见 PC 端"));
            sections.add(section("复苏记录", rows));
        } else if ("shuHouZhenTongPeiFang".equals(type)) {
            List<Map<String, Object>> rows = new ArrayList<>();
            Object list = d.get("zhenTongMethodList");
            if (list instanceof List) {
                int i = 1;
                for (Object o : (List<?>) list) {
                    if (o instanceof Document) {
                        Document od = (Document) o;
                        rows.add(row("方案" + (i++),
                                firstNonBlank(od.getString("name"), od.getString("zhenTongMethod"),
                                        od.getString("mode"), "方案已配置（详见 PC 端）")));
                    } else if (o != null) {
                        rows.add(row("方案" + (i++), String.valueOf(o)));
                    }
                }
            }
            if (rows.isEmpty()) rows.add(row("状态", "未配置术后镇痛"));
            sections.add(section("镇痛方案", rows));
        }
        return sections;
    }

    private String firstNonBlank(String... vals) {
        for (String v : vals) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }

    /**
     * 文书字段敏感键过滤：复苏单为全字段平铺展示，身份证/电话/住址等
     * 与复苏记录无关的个人敏感字段不得随文书下发（最小必要）。
     */
    static boolean isSensitiveKey(String key) {
        if (key == null) return true;
        String k = key.toLowerCase();
        return k.contains("social") || k.contains("idcard")
                || k.contains("identity") || k.contains("phone")
                || k.contains("mobile") || k.contains("tel")
                || k.contains("address") || k.contains("pwd")
                || k.contains("password") || k.contains("patientid")
                || k.contains("visitid");
    }

    private String shortId(String id) {
        if (id == null || id.isBlank()) return null;
        if (id.length() > 12) return id.substring(id.length() - 6);
        return id;
    }

    private Map<String, Object> section(String title, List<Map<String, Object>> rows) {
        List<Map<String, Object>> mutable = new ArrayList<>(rows);
        mutable.removeIf(r -> r.get("value") == null || String.valueOf(r.get("value")).isBlank());
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("title", title);
        s.put("rows", mutable);
        return s;
    }

    private Map<String, Object> row(String label, String value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("value", value);
        return m;
    }
}
