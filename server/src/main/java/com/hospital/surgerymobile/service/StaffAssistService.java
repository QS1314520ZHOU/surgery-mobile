package com.hospital.surgerymobile.service;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A03 工作事项汇总 / A04 自然语言统计查询。
 * 基线为确定性模板与固定参数映射；可选大模型层仅做计数文案整理（A03）
 * 与意图解析到固定参数（A04，白名单校验），未配置/失败自动回退基线。
 * 不生成或执行任意数据库查询，不自动提供医疗决策；处理状态以业务记录为准。
 */
@Service
public class StaffAssistService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** A04 允许的固定指标：关键词 -> stats metrics key / 特殊结果键。 */
    static final Map<String, String> METRIC_KEYWORDS = new LinkedHashMap<>();
    static {
        METRIC_KEYWORDS.put("急诊占比", "urgentRate");
        METRIC_KEYWORDS.put("急诊率", "urgentRate");
        METRIC_KEYWORDS.put("取消率", "cancelRate");
        METRIC_KEYWORDS.put("取消原因", "cancelReasons");
        METRIC_KEYWORDS.put("文书完成率", "documentRate");
        METRIC_KEYWORDS.put("麻醉文书", "documentRate");
        METRIC_KEYWORDS.put("核查完成率", "preopCheckRate");
        METRIC_KEYWORDS.put("术前核查", "preopCheckRate");
        METRIC_KEYWORDS.put("随访回收率", "surveyRecoveryRate");
        METRIC_KEYWORDS.put("问卷回收", "surveyRecoveryRate");
        METRIC_KEYWORDS.put("访视完成率", "visitCompletionRate");
        METRIC_KEYWORDS.put("术后访视", "visitCompletionRate");
        METRIC_KEYWORDS.put("科室手术量", "deptVolume");
        METRIC_KEYWORDS.put("手术间工作量", "roomUtilization");
        METRIC_KEYWORDS.put("手术间周转", "roomUtilization");
        METRIC_KEYWORDS.put("手术量", "operationVolume");
        METRIC_KEYWORDS.put("手术台次", "operationVolume");
    }

    private final StaffService staffService;
    private final StaffExtrasService extras;
    private final LlmService llm;

    @org.springframework.beans.factory.annotation.Autowired
    public StaffAssistService(StaffService staffService, StaffExtrasService extras,
                              LlmService llm) {
        this.staffService = staffService;
        this.extras = extras;
        this.llm = llm == null ? LlmService.disabled() : llm;
    }

    public StaffAssistService(StaffService staffService, StaffExtrasService extras) {
        this(staffService, extras, LlmService.disabled());
    }

    /** A03：基于当前医护可见待办（已含咨询/访视/交接汇总）生成当日摘要。 */
    public Map<String, Object> workSummary(String token) {
        staffService.requireStaff(token);
        Map<String, Object> notifications = extras.notifications(token);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = notifications.get("list") instanceof List
                ? (List<Map<String, Object>>) notifications.get("list") : List.of();
        return applyLlmWorkSummary(summarize(list, LocalDate.now(ZONE)), llm);
    }

    /**
     * A03 模型层：仅把计数/类型（不含患者姓名、诊断、事项正文）喂模型
     * 生成自然语言摘要 aiSummary；原始计数与模板 summary 始终保留，
     * 模型文案不替代业务数据。未启用/失败保持 mode=template。
     */
    static Map<String, Object> applyLlmWorkSummary(Map<String, Object> out, LlmService llm) {
        out.put("aiSummary", null);
        if (llm == null || !llm.isEnabled()) return out;
        StringBuilder counts = new StringBuilder();
        if (out.get("sections") instanceof List) {
            for (Object o : (List<?>) out.get("sections")) {
                if (o instanceof Map) {
                    Map<?, ?> sec = (Map<?, ?>) o;
                    counts.append(sec.get("label")).append("待处理 ")
                            .append(sec.get("pendingCount")).append(" 项；");
                }
            }
        }
        String prompt = "你是医护工作助手。根据以下今日工作计数，用一两句中文概括工作重点"
                + "并提示先处理高优先级与超时项。只能使用给定计数，不得编造患者、病情或"
                + "医疗建议，不得给出医疗决策。计数：待处理总数 " + out.get("pendingCount")
                + "，高优先级 " + out.get("highPriorityCount")
                + "，已超时 " + out.get("overdueCount") + "；" + counts;
        var generated = llm.generate(prompt);
        if (generated.isPresent()) {
            out.put("mode", "llm");
            out.put("model", llm.model());
            out.put("aiSummary", generated.get());
            out.put("note", "aiSummary 为模型基于计数整理的文案，仅辅助导航；"
                    + "原始计数与处理状态以待办/咨询/访视/交接业务记录为准");
        }
        return out;
    }

    static Map<String, Object> summarize(List<Map<String, Object>> list, LocalDate date) {
        Map<String, List<Map<String, Object>>> bySection = new LinkedHashMap<>();
        bySection.put("tasks", new ArrayList<>());
        bySection.put("consult", new ArrayList<>());
        bySection.put("visits", new ArrayList<>());
        bySection.put("handover", new ArrayList<>());
        long overdue = 0;
        long high = 0;
        long pending = 0;
        for (Map<String, Object> item : list == null ? List.<Map<String, Object>>of() : list) {
            String source = String.valueOf(item.getOrDefault("source", ""));
            String section = source.contains("咨询") ? "consult"
                    : source.contains("访视") ? "visits"
                    : source.contains("交接") ? "handover" : "tasks";
            bySection.get(section).add(item);
            if (!"processed".equals(item.get("status"))) pending++;
            if (Boolean.TRUE.equals(item.get("overdue"))) overdue++;
            if ("high".equals(item.get("priority"))) high++;
        }
        List<Map<String, Object>> sections = new ArrayList<>();
        sections.add(section("tasks", "待办事项", "tasks", bySection.get("tasks")));
        sections.add(section("consult", "咨询留言", "consult", bySection.get("consult")));
        sections.add(section("visits", "术后访视", "visits", bySection.get("visits")));
        sections.add(section("handover", "交接班", "handover", bySection.get("handover")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date.toString());
        out.put("timeRange", Map.of("from", date.toString(), "to", date.toString(),
                "timezone", "Asia/Shanghai"));
        out.put("mode", "template");
        out.put("summary", "今日共 " + pending + " 项待处理（待办 "
                + bySection.get("tasks").size() + "、咨询 " + bySection.get("consult").size()
                + "、访视 " + bySection.get("visits").size() + "、交接 "
                + bySection.get("handover").size() + "），其中高优先级 " + high
                + " 项、已超时 " + overdue + " 项。");
        out.put("pendingCount", pending);
        out.put("overdueCount", overdue);
        out.put("highPriorityCount", high);
        out.put("sections", sections);
        out.put("generatedAt", Instant.now().toString());
        out.put("note", "模板汇总（非模型生成），仅辅助导航；处理状态以待办/咨询/访视/交接业务记录为准");
        return out;
    }

    private static Map<String, Object> section(String key, String label, String entry,
                                               List<Map<String, Object>> items) {
        long pending = items.stream()
                .filter(i -> !"processed".equals(i.get("status"))).count();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("entry", entry);
        m.put("count", items.size());
        m.put("pendingCount", pending);
        m.put("items", items);
        return m;
    }

    /** A04：自然语言映射到固定指标/周期，复用质控统计；无法识别返回可选条件。 */
    public Map<String, Object> statsQuery(String token, String question) {
        staffService.requireStaff(token);
        Map<String, Object> parsed = resolveParsed(question, llm);
        if (!Boolean.TRUE.equals(parsed.get("recognized"))) {
            return parsed;
        }
        int days = ((Number) parsed.get("days")).intValue();
        String metricKey = String.valueOf(parsed.get("metricKey"));
        Map<String, Object> stats = staffService.stats(token, days);
        Object result = null;
        if (stats.get("metrics") instanceof List) {
            for (Object o : (List<?>) stats.get("metrics")) {
                if (o instanceof Map && metricKey.equals(((Map<?, ?>) o).get("key"))) {
                    result = o;
                }
            }
        }
        if (result == null) {
            result = stats.get(metricKey);
        }
        Map<String, Object> out = new LinkedHashMap<>(parsed);
        // 科室条件：仅在科室手术量结果中按已出现的科室名过滤，不拼任意查询
        String dept = parsed.get("dept") == null ? null : String.valueOf(parsed.get("dept"));
        if (dept != null && result instanceof List) {
            List<Object> filtered = new ArrayList<>();
            for (Object o : (List<?>) result) {
                if (o instanceof Map && dept.equals(((Map<?, ?>) o).get("dept"))) {
                    filtered.add(o);
                }
            }
            out.put("deptMatched", !filtered.isEmpty());
            result = filtered;
        }
        out.put("result", result);
        out.put("meta", stats.get("meta"));
        out.put("cancelReasonNote", stats.get("cancelReasonNote"));
        out.put("note", "固定指标映射查询（parseMode="
                + out.getOrDefault("parseMode", "rule")
                + "），未生成或执行任意数据库查询；口径见 result.definition 与 meta");
        return out;
    }

    static Map<String, Object> parseQuestion(String question) {
        Map<String, Object> out = new LinkedHashMap<>();
        String q = question == null ? "" : question.trim();
        String metricKey = null;
        String matched = null;
        for (Map.Entry<String, String> e : METRIC_KEYWORDS.entrySet()) {
            if (q.contains(e.getKey())) {
                metricKey = e.getValue();
                matched = e.getKey();
                break;
            }
        }
        int days = q.contains("30天") || q.contains("一个月") || q.contains("近一月")
                ? 30 : q.contains("14天") || q.contains("两周") || q.contains("半个月")
                ? 14 : q.contains("7天") || q.contains("一周") || q.contains("近一周")
                ? 7 : 14;
        out.put("question", q);
        out.put("days", days);
        out.put("parseMode", "rule");
        if (metricKey == null) {
            out.put("recognized", false);
            out.put("message", "无法识别该统计问题，请从可选指标中选择或换一种说法");
            out.put("options", options());
            return out;
        }
        out.put("recognized", true);
        out.put("metricKey", metricKey);
        out.put("matchedKeyword", matched);
        // 科室名粗提取：形如「骨科/普外科…」且问题含科室手术量语义时记录，
        // 实际匹配以统计结果中已出现的科室名为准（deptMatched）。
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("([\\u4e00-\\u9fa5]{2,6}科)").matcher(q);
        String dept = null;
        while (m.find()) {
            String cand = m.group(1);
            for (String sep : new String[]{"月", "天", "周"}) {
                int idx = cand.lastIndexOf(sep);
                if (idx >= 0 && idx + 1 < cand.length()) cand = cand.substring(idx + 1);
            }
            if (cand.startsWith("近")) cand = cand.substring(1);
            if (cand.endsWith("科科")) cand = cand.substring(0, cand.length() - 1);
            if (cand.length() >= 2 && !"科室".equals(cand)
                    && (dept == null || cand.length() < dept.length())) {
                dept = cand;
            }
        }
        if (dept != null) {
            out.put("dept", dept);
        }
        out.put("conditions", Map.of("metricKey", metricKey, "days", days,
                "dept", out.getOrDefault("dept", "全部")));
        return out;
    }

    /**
     * A04 解析：先固定映射（parseMode=rule）；未识别且模型可用时，
     * 模型仅把问题解析为固定指标/周期/科室 JSON，白名单校验后
     * 再走现有统计（parseMode=llm）。禁止模型生成查询语句；
     * 非法意图整体丢弃，回退未识别响应。
     */
    static Map<String, Object> resolveParsed(String question, LlmService llm) {
        Map<String, Object> parsed = parseQuestion(question);
        if (Boolean.TRUE.equals(parsed.get("recognized"))
                || llm == null || !llm.isEnabled()) {
            return parsed;
        }
        StringBuilder keys = new StringBuilder();
        for (Map<String, Object> o : options()) {
            keys.append(o.get("metricKey")).append("（").append(o.get("label")).append("） ");
        }
        String prompt = "把统计问题解析为 JSON，只输出 JSON，不要解释。格式："
                + "{\"metricKey\":\"<指标>\",\"days\":<7或14或30>,\"dept\":\"<科室名或空>\"}。"
                + "metricKey 只能取：" + keys
                + "。无法对应时 metricKey 输出空字符串。不得生成 SQL 或查询语句。问题："
                + (question == null ? "" : question.trim());
        var generated = llm.generate(prompt);
        if (generated.isEmpty()) return parsed;
        Map<String, Object> intent = parseLlmIntent(generated.get(), question);
        return intent == null ? parsed : intent;
    }

    /** 模型意图白名单校验：指标/周期非法整体丢弃（null），科室非法仅丢科室。 */
    static Map<String, Object> parseLlmIntent(String text, String question) {
        if (text == null) return null;
        java.util.regex.Matcher mm = java.util.regex.Pattern
                .compile("\"metricKey\"\\s*:\\s*\"([A-Za-z]+)\"").matcher(text);
        if (!mm.find()) return null;
        String metricKey = mm.group(1);
        boolean allowed = options().stream()
                .anyMatch(o -> metricKey.equals(o.get("metricKey")));
        if (!allowed) return null;
        int days = 14;
        java.util.regex.Matcher dm = java.util.regex.Pattern
                .compile("\"days\"\\s*:\\s*(\\d+)").matcher(text);
        if (dm.find()) {
            int d = Integer.parseInt(dm.group(1));
            if (d != 7 && d != 14 && d != 30) return null;
            days = d;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("question", question == null ? "" : question.trim());
        out.put("days", days);
        out.put("parseMode", "llm");
        out.put("recognized", true);
        out.put("metricKey", metricKey);
        java.util.regex.Matcher deptM = java.util.regex.Pattern
                .compile("\"dept\"\\s*:\\s*\"([^\"]*)\"").matcher(text);
        if (deptM.find()) {
            String dept = deptM.group(1).trim();
            if (dept.matches("[\\u4e00-\\u9fa5]{1,9}科")) {
                out.put("dept", dept);
            }
        }
        out.put("conditions", Map.of("metricKey", metricKey, "days", days,
                "dept", out.getOrDefault("dept", "全部")));
        return out;
    }

    static List<Map<String, Object>> options() {
        List<Map<String, Object>> opts = new ArrayList<>();
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("operationVolume", "手术量");
        labels.put("urgentRate", "急诊占比");
        labels.put("cancelRate", "取消率");
        labels.put("cancelReasons", "取消原因");
        labels.put("documentRate", "麻醉文书完成率");
        labels.put("preopCheckRate", "术前核查完成率");
        labels.put("surveyRecoveryRate", "随访回收率");
        labels.put("visitCompletionRate", "术后访视完成率");
        labels.put("deptVolume", "科室手术量");
        labels.put("roomUtilization", "手术间工作量/周转");
        labels.forEach((k, v) -> opts.add(Map.of("metricKey", k, "label", v,
                "example", "近7天" + v)));
        return opts;
    }
}
