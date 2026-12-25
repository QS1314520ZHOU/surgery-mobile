package com.hospital.surgerymobile.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 医护 AI 草稿扩展测试：mock 协作 Service 与假 LlmService，
 * 不连 Mongo、不连真实模型。覆盖模板回退（llm disabled）、
 * status 不被模型改、脱敏、参数校验、咨询草稿不自动发送、
 * 排班重叠检测。
 */
class StaffAiServiceTest {

    /** 假大模型：记录 prompt，返回预置文本。 */
    static class FakeLlm extends LlmService {
        private final String response;
        String lastPrompt;
        int calls;

        FakeLlm(String response) {
            super(new ObjectMapper(), null, true, "ollama",
                    "http://127.0.0.1:11434", "fake-model", "", 30, false);
            this.response = response;
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public Optional<String> generate(String prompt) {
            calls++;
            lastPrompt = prompt;
            return Optional.ofNullable(response);
        }
    }

    static class Fixture {
        final StaffService staff = mock(StaffService.class);
        final StaffExtrasService extras = mock(StaffExtrasService.class);
        final BusinessLoopService loop = mock(BusinessLoopService.class);
        final QualityConsultService qualityConsult = mock(QualityConsultService.class);
        final StaffHandoverService handovers = mock(StaffHandoverService.class);

        StaffAiService service(LlmService llm) {
            return new StaffAiService(staff, extras, loop, qualityConsult,
                    handovers, llm);
        }
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOf(Map<String, Object> out, String key) {
        return (List<Map<String, Object>>) out.get(key);
    }

    private static Map<String, Object> itemByKey(List<Map<String, Object>> items,
                                                 String key) {
        return items.stream().filter(i -> key.equals(i.get("key")))
                .findFirst().orElseThrow();
    }

    // ---------- 1. 术前核查清单 ----------

    private Fixture preopFixture() {
        Fixture f = new Fixture();
        when(f.staff.patientDetail(anyString(), anyString())).thenReturn(map(
                "operId", "op1",
                "patient", map("name", "张三", "visitID", "V1001"),
                "applied", map("nishiOper", "腹腔镜胆囊切除术", "srcDeptName", "普外科"),
                "schedule", map("operRoom", "1间",
                        "planTime", Instant.parse("2026-12-26T00:00:00Z")),
                "timeline", map("phaseLabel", "术前准备")));
        when(f.extras.completeness(anyString(), anyString())).thenReturn(map(
                "operId", "op1",
                "items", List.of(
                        map("key", "schedule", "label", "手术安排", "status", "ok",
                                "detail", "已排班", "source", "手术安排"),
                        map("key", "diagnosis", "label", "诊断", "status", "ok",
                                "detail", "已记录", "source", "基本信息"),
                        map("key", "anesthesia", "label", "麻醉方式", "status", "ok",
                                "detail", "全麻", "source", "麻醉单"),
                        map("key", "asa", "label", "ASA", "status", "unknown",
                                "detail", "麻醉单未生成，无法判定", "source", "麻醉单"),
                        map("key", "fasting", "label", "禁食信息", "status", "unknown",
                                "detail", "麻醉单未生成，无法判定", "source", "麻醉单"),
                        map("key", "documents", "label", "四类文书", "status", "missing",
                                "detail", "已生成 2/4", "source", "文书"),
                        map("key", "prepAck", "label", "患者准备确认", "status", "missing",
                                "detail", "患者尚未确认", "source", "准备确认（本系统）"))));
        when(f.extras.listChecks(anyString(), anyString())).thenReturn(map(
                "list", List.of(
                        map("item", "身份/腕带核对", "checked", true),
                        map("item", "禁食禁饮确认", "checked", true),
                        map("item", "过敏史复核", "checked", false)),
                "items", StaffExtrasService.CHECK_ITEMS));
        when(f.loop.staffQuestionnaire(anyString(), anyString())).thenReturn(map(
                "submitted", true, "reviewStatus", "pending"));
        when(f.loop.prepPublication(anyString(), anyString())).thenReturn(map(
                "version", null, "items", List.of(), "patientAckAt", null));
        return f;
    }

    @Test
    void preopTemplateFallbackUnknownNotFaked() {
        Map<String, Object> out = preopFixture()
                .service(LlmService.disabled()).preopChecklist("token", "op1");
        assertEquals("template", out.get("mode"));
        assertFalse(out.containsKey("model"));
        assertEquals("op1", out.get("operId"));
        assertTrue(String.valueOf(out.get("title")).contains("腹腔镜胆囊切除术"));
        List<Map<String, Object>> items = listOf(out, "items");
        assertEquals("done", itemByKey(items, "schedule").get("status"));
        assertEquals("unknown", itemByKey(items, "fasting").get("status"));
        assertEquals("unknown", itemByKey(items, "asa").get("status"));
        assertEquals("pending", itemByKey(items, "documents").get("status"));
        assertEquals("pending", itemByKey(items, "checks").get("status"));
        assertTrue(String.valueOf(itemByKey(items, "checks").get("detail"))
                .contains("未确认"));
        assertEquals("pending", itemByKey(items, "questionnaire").get("status"));
        assertEquals("pending", itemByKey(items, "prepPublish").get("status"));
        String draft = String.valueOf(out.get("draftText"));
        assertTrue(draft.contains("[未知] 禁食禁饮"));
        assertTrue(draft.contains("[待处理] 术前核查"));
        assertFalse(draft.contains("张三"));
        assertFalse(draft.contains("V1001"));
        assertNotNull(out.get("generatedAt"));
    }

    @Test
    void preopLlmCannotChangeStatus() {
        // 模型声称全部完成且说明与状态矛盾 -> 整体回退模板
        FakeLlm lying = new FakeLlm("{\"draftText\":\"手术安排、诊断、麻醉方式、ASA、"
                + "禁食禁饮、四类文书、术前核查、术前问卷、准备事项发布、患者准备确认"
                + "全部完成。\",\"details\":{\"checks\":\"已完成全部核查\"}}");
        Map<String, Object> out = preopFixture().service(lying)
                .preopChecklist("token", "op1");
        assertEquals("template", out.get("mode"));
        assertEquals("pending",
                itemByKey(listOf(out, "items"), "checks").get("status"));
        // prompt 不含患者标识
        assertFalse(lying.lastPrompt.contains("张三"));
        assertFalse(lying.lastPrompt.contains("V1001"));

        // 合法润色被接受，但 status 仍以规则为准
        FakeLlm ok = new FakeLlm("{\"draftText\":\"清单如下：手术安排已完成，诊断已完成，"
                + "麻醉方式已完成，ASA 未知，禁食禁饮未知，四类文书待处理，"
                + "术前核查待处理，术前问卷待处理，准备事项发布待处理，"
                + "患者准备确认待处理。\",\"details\":{\"checks\":\"尚有项目待确认\"}}");
        Map<String, Object> out2 = preopFixture().service(ok)
                .preopChecklist("token", "op1");
        assertEquals("llm", out2.get("mode"));
        assertEquals("fake-model", out2.get("model"));
        Map<String, Object> checks = itemByKey(listOf(out2, "items"), "checks");
        assertEquals("pending", checks.get("status"));
        assertEquals("尚有项目待确认", checks.get("detail"));
        assertEquals("unknown",
                itemByKey(listOf(out2, "items"), "fasting").get("status"));

        // 解析失败回退模板全文
        Map<String, Object> out3 = preopFixture().service(new FakeLlm("不是JSON"))
                .preopChecklist("token", "op1");
        assertEquals("template", out3.get("mode"));
    }

    // ---------- 2. 交接班草稿 ----------

    private Fixture handoverFixture() {
        Fixture f = new Fixture();
        when(f.extras.notifications(anyString())).thenReturn(map(
                "list", List.of(
                        map("source", "急诊", "level", "high", "status", "pending",
                                "overdue", true, "title", "今日急诊 2 台",
                                "body", "请优先关注绿色通道与接台"),
                        map("source", "术前核查", "level", "mid", "status", "pending",
                                "overdue", false, "title", "术前核查未完成：张三",
                                "body", "已完成 2/6 项"),
                        map("source", "咨询留言", "level", "mid", "status", "pending",
                                "overdue", false, "title", "咨询留言待回复 5 条",
                                "body", "患者咨询留言待回复"),
                        map("source", "术后访视", "level", "mid", "status", "processed",
                                "overdue", false, "title", "术后访视待处理 3 台",
                                "body", "已处理")),
                "pendingCount", 3));
        when(f.qualityConsult.staffConsultMessages(anyString(), eq("pending")))
                .thenReturn(map("pendingCount", 5L));
        when(f.extras.visits(anyString(), eq("pending")))
                .thenReturn(map("pendingCount", 3));
        when(f.handovers.list(anyString(), eq("in")))
                .thenReturn(map("pendingInCount", 2L));
        return f;
    }

    @Test
    void handoverTemplateCountsAndDraft() {
        Map<String, Object> out = handoverFixture()
                .service(LlmService.disabled()).handoverDraft("token", "夜班");
        assertEquals("template", out.get("mode"));
        assertEquals("夜班", out.get("shift"));
        @SuppressWarnings("unchecked")
        Map<String, Object> counts = (Map<String, Object>) out.get("counts");
        assertEquals(3L, counts.get("pending"));
        assertEquals(1L, counts.get("overdue"));
        assertEquals(1L, counts.get("highPriority"));
        assertEquals(5L, counts.get("consult"));
        assertEquals(3L, counts.get("visits"));
        assertEquals(2L, counts.get("handover"));
        assertEquals(2L, counts.get("tasks"));
        String draft = String.valueOf(out.get("draftText"));
        // 模板可含事项标题供医护编辑
        assertTrue(draft.contains("术前核查未完成：张三"));
        assertTrue(draft.contains("高优先级"));
        assertTrue(draft.contains("已超时"));
        assertTrue(String.valueOf(out.get("note")).contains("未自动创建交接班"));
    }

    @Test
    void handoverLlmOnlyCountsNoTitles() {
        FakeLlm llm = new FakeLlm("今夜先处理超时急诊待办，再跟进咨询与访视。");
        Map<String, Object> out = handoverFixture().service(llm)
                .handoverDraft("token", null);
        assertEquals("llm", out.get("mode"));
        assertEquals("fake-model", out.get("model"));
        // 喂模型只喂计数与类型，不含事项标题/患者信息
        assertFalse(llm.lastPrompt.contains("张三"));
        assertFalse(llm.lastPrompt.contains("术前核查未完成"));
        String draft = String.valueOf(out.get("draftText"));
        assertTrue(draft.startsWith("今夜先处理"));
        assertTrue(draft.contains("【系统明细，供编辑】"));
        assertTrue(draft.contains("术前核查未完成：张三"));
    }

    // ---------- 3. 咨询回复草稿 ----------

    private Fixture consultFixture(String content, String status,
                                   String transferStatus) {
        Fixture f = new Fixture();
        when(f.qualityConsult.staffConsultMessage(anyString(), anyString()))
                .thenReturn(map("id", "msg1", "content", content,
                        "status", status, "transferStatus", transferStatus));
        return f;
    }

    @Test
    void consultTemplateMedicalDraftNotAutoSent() {
        Fixture f = consultFixture(
                "伤口很痛，能不能吃止痛药？我的电话是13812345678",
                "pending", "none");
        Map<String, Object> out = f.service(LlmService.disabled())
                .consultReplyDraft("token", "msg1");
        assertEquals("template", out.get("mode"));
        assertEquals("msg1", out.get("messageId"));
        assertEquals("用药咨询", out.get("category"));
        assertEquals("pending", out.get("status"));
        String draft = String.valueOf(out.get("draftText"));
        assertTrue(draft.contains("需医护补充"));
        assertTrue(draft.contains("线下"));
        assertTrue(draft.contains("不能据此调整用药"));
        assertFalse(draft.contains("13812345678"));
        assertFalse(String.valueOf(out.get("questionSummary")).contains("13812345678"));
        assertTrue(String.valueOf(out.get("note")).contains("未自动发送"));
        assertTrue(String.valueOf(out.get("note")).contains("待回复"));
        // 不自动发送语义：从未调用现有 reply 接口
        verify(f.qualityConsult, never())
                .replyConsultMessage(anyString(), anyString(), anyMap());
    }

    @Test
    void consultResolvedStillDraftsWithStatusLabel() {
        Map<String, Object> out = consultFixture("手术几点开始？", "pending", "resolved")
                .service(LlmService.disabled()).consultReplyDraft("token", "msg1");
        assertEquals("手术安排咨询", out.get("category"));
        assertTrue(String.valueOf(out.get("note")).contains("转人工已办结"));
        assertTrue(String.valueOf(out.get("draftText")).contains("需医护补充"));
    }

    @Test
    void consultLlmDesensitizedAndDosageGuard() {
        String content = "发烧了怎么办，身份证110101199001011234，电话138 1234 5678";
        // 模型给出剂量 -> 回退模板
        FakeLlm bad = new FakeLlm("您好。【需医护补充：说明】建议服用退烧药10mg。");
        Map<String, Object> out = consultFixture(content, "pending", "none")
                .service(bad).consultReplyDraft("token", "msg1");
        assertEquals("template", out.get("mode"));
        assertFalse(bad.lastPrompt.contains("110101199001011234"));
        assertFalse(bad.lastPrompt.contains("138"));
        assertTrue(bad.lastPrompt.contains("已脱敏"));

        // 合法草稿被接受，线下评估提示由本地补齐
        FakeLlm ok = new FakeLlm("您好，感谢留言。【需医护补充：核对后的说明】请耐心等待。");
        Map<String, Object> out2 = consultFixture(content, "pending", "none")
                .service(ok).consultReplyDraft("token", "msg1");
        assertEquals("llm", out2.get("mode"));
        assertTrue(String.valueOf(out2.get("draftText")).contains("线下"));
    }

    // ---------- 4. 质控分析 ----------

    private static Map<String, Object> metric(String key, String label,
                                              long num, long den, Double rate) {
        return map("key", key, "label", label, "numerator", num,
                "denominator", den, "rate", rate);
    }

    private Fixture qualityFixture(Map<String, Object> stats) {
        Fixture f = new Fixture();
        when(f.staff.stats(anyString(), anyInt())).thenReturn(stats);
        return f;
    }

    @Test
    void qualityTemplateFindsAnomalies() {
        Map<String, Object> stats = map(
                "metrics", List.of(
                        metric("operationVolume", "手术量", 40, 40, 100.0),
                        metric("documentRate", "麻醉文书完成率", 20, 40, 50.0),
                        metric("preopCheckRate", "术前核查完成率", 228, 240, 95.0),
                        metric("surveyRecoveryRate", "随访回收率", 18, 20, 90.0),
                        metric("visitCompletionRate", "术后访视完成率", 10, 20, 50.0),
                        metric("cancelRate", "取消率", 4, 40, 10.0),
                        metric("urgentRate", "急诊占比", 4, 40, 10.0)),
                "cancelReasons", List.of(map("reason", "原因未记录",
                        "count", 3L, "rate", 75.0)),
                "cancelTotal", 4L,
                "roomUtilization", List.of(map("room", "1间", "count", 20L,
                        "avgTurnoverMinutes", 200.0, "turnoverSamples", 10)));
        Map<String, Object> out = qualityFixture(stats)
                .service(LlmService.disabled()).qualityAnalysis("token", null);
        assertEquals("template", out.get("mode"));
        assertEquals(14, out.get("days"));
        List<Map<String, Object>> findings = listOf(out, "findings");
        List<String> labels = findings.stream()
                .map(x -> String.valueOf(x.get("label")))
                .collect(java.util.stream.Collectors.toList());
        assertTrue(labels.contains("麻醉文书完成率"));
        assertTrue(labels.contains("术后访视完成率"));
        assertTrue(labels.contains("取消率"));
        assertTrue(labels.contains("取消原因首位"));
        assertTrue(labels.contains("手术间周转间隔偏长"));
        assertFalse(labels.contains("术前核查完成率"));
        assertFalse(((List<?>) out.get("suggestions")).isEmpty());
        assertTrue(String.valueOf(out.get("draftText")).contains("近 14 天"));

        // 模型草稿提及关注项才接受，findings 保持规则结果
        FakeLlm llm = new FakeLlm("近7天麻醉文书完成率明显偏低，术后访视完成率明显偏低，"
                + "取消率偏高，取消原因首位为原因未记录，手术间周转间隔偏长，"
                + "建议逐台核对补录并补齐登记。");
        Map<String, Object> out2 = qualityFixture(stats).service(llm)
                .qualityAnalysis("token", 7);
        assertEquals("llm", out2.get("mode"));
        assertEquals(findings.size(), listOf(out2, "findings").size());
        assertFalse(llm.lastPrompt.contains("张三"));
    }

    @Test
    void qualityNoAnomalyAndNoDataHonest() {
        Map<String, Object> okStats = map(
                "metrics", List.of(
                        metric("operationVolume", "手术量", 40, 40, 100.0),
                        metric("documentRate", "麻醉文书完成率", 39, 40, 97.5),
                        metric("preopCheckRate", "术前核查完成率", 235, 240, 97.9),
                        metric("surveyRecoveryRate", "随访回收率", 19, 20, 95.0),
                        metric("visitCompletionRate", "术后访视完成率", 19, 20, 95.0),
                        metric("cancelRate", "取消率", 0, 40, 0.0),
                        metric("urgentRate", "急诊占比", 4, 40, 10.0)),
                "cancelReasons", List.of(),
                "cancelTotal", 0L,
                "roomUtilization", List.of(map("room", "1间", "count", 20L,
                        "avgTurnoverMinutes", 60.0, "turnoverSamples", 10)));
        Map<String, Object> out = qualityFixture(okStats)
                .service(LlmService.disabled()).qualityAnalysis("token", 30);
        assertTrue(listOf(out, "findings").isEmpty());
        assertTrue(String.valueOf(out.get("draftText")).contains("未发现明显异常"));

        Map<String, Object> emptyStats = map(
                "metrics", List.of(
                        metric("operationVolume", "手术量", 0, 0, null),
                        metric("documentRate", "麻醉文书完成率", 0, 0, null)),
                "cancelReasons", List.of(),
                "cancelTotal", 0L,
                "roomUtilization", List.of());
        Map<String, Object> out2 = qualityFixture(emptyStats)
                .service(LlmService.disabled()).qualityAnalysis("token", 14);
        List<Map<String, Object>> findings = listOf(out2, "findings");
        assertEquals(1, findings.size());
        assertTrue(String.valueOf(findings.get(0).get("comment"))
                .contains("不视为正常"));
        assertFalse(String.valueOf(out2.get("draftText")).contains("未发现明显异常"));
    }

    // ---------- 5. 访视文本结构化 ----------

    private Fixture visitFixture() {
        Fixture f = new Fixture();
        when(f.staff.patientDetail(anyString(), anyString()))
                .thenReturn(map("operId", "op1"));
        return f;
    }

    @Test
    void visitTemplateExtractionNoFabrication() {
        String text = "术后第2天，疼痛3分。无恶心呕吐。下床活动可，"
                + "已进流食。体温36.8℃。联系电话13812345678。";
        Map<String, Object> out = visitFixture()
                .service(LlmService.disabled()).visitStructure("token", "op1", text);
        assertEquals("template", out.get("mode"));
        List<Map<String, Object>> entries = listOf(out, "entries");
        List<String> labels = entries.stream()
                .map(x -> String.valueOf(x.get("label")))
                .collect(java.util.stream.Collectors.toList());
        assertTrue(labels.contains("疼痛"));
        assertTrue(labels.contains("恶心呕吐"));
        assertTrue(labels.contains("活动"));
        assertTrue(labels.contains("进食"));
        assertTrue(labels.contains("体温"));
        assertFalse(labels.contains("伤口"));
        String draft = String.valueOf(out.get("draftText"));
        assertTrue(draft.contains("疼痛3分"));
        assertTrue(draft.contains("无恶心呕吐"));
        assertFalse(draft.contains("13812345678"));

        // 无关键词文本：条目为空、如实说明，不编造
        Map<String, Object> out2 = visitFixture()
                .service(LlmService.disabled())
                .visitStructure("token", "op1", "今日查房，情况平稳。");
        assertTrue(listOf(out2, "entries").isEmpty());
        assertTrue(String.valueOf(out2.get("draftText")).contains("未能按关键词抽取"));
    }

    @Test
    void visitLlmMustKeepOriginalNumbers() {
        String text = "疼痛3分。无恶心。";
        // 模型改数值 -> 回退模板抽取
        FakeLlm bad = new FakeLlm("{\"entries\":[{\"label\":\"疼痛\","
                + "\"value\":\"疼痛评分9分\"}]}");
        Map<String, Object> out = visitFixture().service(bad)
                .visitStructure("token", "op1", text);
        assertEquals("template", out.get("mode"));
        assertTrue(String.valueOf(out.get("draftText")).contains("疼痛3分"));

        // 模型编造未提及条目 -> 回退
        FakeLlm invented = new FakeLlm("{\"entries\":[{\"label\":\"伤口\","
                + "\"value\":\"伤口愈合良好\"}]}");
        assertEquals("template", visitFixture().service(invented)
                .visitStructure("token", "op1", text).get("mode"));

        // 合法整理被接受
        FakeLlm ok = new FakeLlm("{\"entries\":[{\"label\":\"疼痛\","
                + "\"value\":\"疼痛评分3分\"},{\"label\":\"恶心呕吐\","
                + "\"value\":\"无恶心\"}]}");
        Map<String, Object> out3 = visitFixture().service(ok)
                .visitStructure("token", "op1", text);
        assertEquals("llm", out3.get("mode"));
        assertEquals(2, listOf(out3, "entries").size());
    }

    // ---------- 6. 排班冲突解释 ----------

    private static Map<String, Object> scheduleRow(String room, String index,
                                                   String planIso, String flag) {
        return map("operRoom", room, "operIndex", index,
                "operName", "腹腔镜手术",
                "planTime", planIso == null ? null : Instant.parse(planIso),
                "scheduleFlag", flag, "phaseLabel", "已安排");
    }

    @Test
    void scheduleOverlapShortGapMissingDetection() {
        List<Map<String, Object>> rows = List.of(
                scheduleRow("1间", "1", "2026-12-25T00:00:00Z", "已安排"),
                scheduleRow("1间", "2", "2026-12-25T00:00:00Z", "已安排"),
                scheduleRow("1间", "3", "2026-12-25T00:20:00Z", "已安排"),
                scheduleRow("1间", "4", "2026-12-25T02:00:00Z", "已安排"),
                scheduleRow("2间", "1", null, "已安排"),
                // 已取消同时间不计入冲突
                scheduleRow("1间", "5", "2026-12-25T00:00:00Z", "已取消"),
                scheduleRow("3间", "1", "2026-12-25T00:00:00Z", "已安排"),
                scheduleRow("3间", "2", "2026-12-25T01:00:00Z", "已安排"));
        List<Map<String, Object>> issues = StaffAiService.detectScheduleIssues(rows);
        assertEquals(3, issues.size());
        assertEquals(1, issues.stream()
                .filter(i -> "overlap".equals(i.get("type"))).count());
        assertEquals(1, issues.stream()
                .filter(i -> "short_gap".equals(i.get("type"))).count());
        assertEquals(1, issues.stream()
                .filter(i -> "missing_time".equals(i.get("type"))).count());
        Map<String, Object> overlap = issues.stream()
                .filter(i -> "overlap".equals(i.get("type"))).findFirst().orElseThrow();
        assertEquals("1间", overlap.get("roomName"));
        assertTrue(String.valueOf(overlap.get("detail")).contains("计划时间相同"));
        Map<String, Object> gap = issues.stream()
                .filter(i -> "short_gap".equals(i.get("type"))).findFirst().orElseThrow();
        assertTrue(String.valueOf(gap.get("detail")).contains("20 分钟"));

        // 接口层模板回退 + 草稿含处理建议
        Fixture f = new Fixture();
        when(f.staff.schedule(anyString(), anyString()))
                .thenReturn(map("date", "2026-12-25", "list", rows));
        Map<String, Object> out = f.service(LlmService.disabled())
                .scheduleExplain("token", "2026-12-25");
        assertEquals("template", out.get("mode"));
        assertEquals("2026-12-25", out.get("date"));
        assertEquals(3, listOf(out, "issues").size());
        assertTrue(String.valueOf(out.get("draftText")).contains("处理建议"));
        assertTrue(String.valueOf(out.get("note")).contains("不自动改排班"));
    }

    @Test
    void scheduleNoIssueHonest() {
        Fixture f = new Fixture();
        when(f.staff.schedule(anyString(), anyString())).thenReturn(map(
                "date", "2026-12-25",
                "list", List.of(
                        scheduleRow("1间", "1", "2026-12-25T00:00:00Z", "已安排"),
                        scheduleRow("1间", "2", "2026-12-25T02:00:00Z", "已安排"))));
        Map<String, Object> out = f.service(LlmService.disabled())
                .scheduleExplain("token", "2026-12-25");
        assertTrue(listOf(out, "issues").isEmpty());
        assertTrue(String.valueOf(out.get("draftText")).contains("未检测到"));
    }

    // ---------- 脱敏与参数校验 ----------

    @Test
    void desensitizeMasksPhoneIdAndLongDigits() {
        assertEquals("电话[手机号已脱敏]", StaffAiService.desensitize("电话13812345678"));
        assertEquals("电话[手机号已脱敏]",
                StaffAiService.desensitize("电话138 1234 5678"));
        assertEquals("身份证[身份证号已脱敏]",
                StaffAiService.desensitize("身份证110101199001011234"));
        assertEquals("身份证[身份证号已脱敏]",
                StaffAiService.desensitize("身份证110101 19900101 123X"));
        assertEquals("座机[电话已脱敏]",
                StaffAiService.desensitize("座机010-12345678"));
        assertEquals("编号[长数字已脱敏]",
                StaffAiService.desensitize("编号123456789012"));
        // 正常临床数值不误伤
        assertEquals("体温36.8℃，疼痛3分",
                StaffAiService.desensitize("体温36.8℃，疼痛3分"));
        assertNull(StaffAiService.desensitize(null));
    }

    // ---------- 审计补强：模型输出校验与脱敏边界 ----------

    @Test
    void preopLlmPerItemLieAndDosageRejected() {
        // 正文逐项把 pending 写成已完成（不含"全部完成"）也须回退
        FakeLlm lying = new FakeLlm("{\"draftText\":\"手术安排已完成，诊断已完成，"
                + "麻醉方式已完成，ASA 未知，禁食禁饮未知，四类文书已完成，"
                + "术前核查已完成，术前问卷已完成，准备事项发布已完成，"
                + "患者准备确认已完成。\"}");
        assertEquals("template", preopFixture().service(lying)
                .preopChecklist("token", "op1").get("mode"));
        // 正文含剂量指令回退
        FakeLlm dose = new FakeLlm("{\"draftText\":\"手术安排已完成，诊断已完成，"
                + "麻醉方式已完成，ASA 未知，禁食禁饮未知，四类文书待处理，"
                + "术前核查待处理，术前问卷待处理，准备事项发布待处理，"
                + "患者准备确认待处理，建议丙泊酚100mg。\"}");
        assertEquals("template", preopFixture().service(dose)
                .preopChecklist("token", "op1").get("mode"));
        // 正文编造计数回退
        FakeLlm invented = new FakeLlm("{\"draftText\":\"共99项：手术安排已完成，"
                + "诊断已完成，麻醉方式已完成，ASA 未知，禁食禁饮未知，"
                + "四类文书待处理，术前核查待处理，术前问卷待处理，"
                + "准备事项发布待处理，患者准备确认待处理。\"}");
        assertEquals("template", preopFixture().service(invented)
                .preopChecklist("token", "op1").get("mode"));
    }

    @Test
    void consultLlmPlaceholderDosageAndInventedNumberRejected() {
        String content = "伤口很痛，能不能吃止痛药？";
        // "无需医护补充"不是占位
        assertEquals("template", consultFixture(content, "pending", "none")
                .service(new FakeLlm("您好，无需医护补充，请放心。"))
                .consultReplyDraft("token", "msg1").get("mode"));
        // 请服用 + 药名（无剂量数字）也拦截
        assertEquals("template", consultFixture(content, "pending", "none")
                .service(new FakeLlm("您好。【需医护补充：说明】请服用布洛芬。"))
                .consultReplyDraft("token", "msg1").get("mode"));
        // g 单位 / 中文数字剂量 / 用药频次
        for (String bad : List.of("您好。【需医护补充：说明】每次0.5g。",
                "您好。【需医护补充：说明】一次一片。",
                "您好。【需医护补充：说明】每天3次。",
                "您好。【需医护补充：说明】已为您安排明天手术。")) {
            assertEquals("template", consultFixture(content, "pending", "none")
                    .service(new FakeLlm(bad))
                    .consultReplyDraft("token", "msg1").get("mode"), bad);
        }
        // 编造回复时限数字（原文没有）回退
        assertEquals("template", consultFixture(content, "pending", "none")
                .service(new FakeLlm("您好。【需医护补充：说明】24小时内回复。"))
                .consultReplyDraft("token", "msg1").get("mode"));
    }

    @Test
    void summaryLlmInventedCountAndAllClearRejected() {
        // 概要编造计数回退模板
        assertEquals("template", handoverFixture()
                .service(new FakeLlm("今夜共有999条待办需处理。"))
                .handoverDraft("token", null).get("mode"));
        // 有待办时声称无待办回退
        assertEquals("template", handoverFixture()
                .service(new FakeLlm("今夜无待办，可正常交接。"))
                .handoverDraft("token", null).get("mode"));
        // 声称已执行回退
        assertEquals("template", handoverFixture()
                .service(new FakeLlm("待办已交接完毕。"))
                .handoverDraft("token", null).get("mode"));
    }

    @Test
    void visitLlmNegationFlipRejected() {
        FakeLlm flipped = new FakeLlm("{\"entries\":[{\"label\":\"恶心呕吐\","
                + "\"value\":\"恶心明显\"}]}");
        Map<String, Object> out = visitFixture().service(flipped)
                .visitStructure("token", "op1", "无恶心。疼痛3分。");
        assertEquals("template", out.get("mode"));
        assertTrue(String.valueOf(out.get("draftText")).contains("无恶心"));
    }

    @Test
    void desensitizeMoreForms() {
        assertEquals("身份证[身份证号已脱敏]",
                StaffAiService.desensitize("身份证110101-19900101-1234"));
        assertEquals("电话[手机号已脱敏]",
                StaffAiService.desensitize("电话138.1234.5678"));
        assertEquals("电话[手机号已脱敏]",
                StaffAiService.desensitize("电话+86 13812345678"));
        assertEquals("电话[手机号已脱敏]",
                StaffAiService.desensitize("电话１３８１２３４５６７８"));
        assertEquals("座机[电话已脱敏]",
                StaffAiService.desensitize("座机01012345678"));
        assertEquals("住院号：[已脱敏]，疼痛3分",
                StaffAiService.desensitize("住院号：12345678，疼痛3分"));
        assertEquals("姓名：[姓名已脱敏]，疼痛3分",
                StaffAiService.desensitize("姓名：张三，疼痛3分"));
        assertEquals("邮箱[邮箱已脱敏]",
                StaffAiService.desensitize("邮箱a.b@example.com"));
    }

    @Test
    void parameterValidation() {
        StaffAiService service = new Fixture().service(LlmService.disabled());
        assertThrows(IllegalArgumentException.class,
                () -> service.preopChecklist("token", " "));
        assertThrows(IllegalArgumentException.class,
                () -> service.preopChecklist("token", "x".repeat(65)));
        assertThrows(IllegalArgumentException.class,
                () -> service.handoverDraft("token", "夜".repeat(51)));
        assertThrows(IllegalArgumentException.class,
                () -> service.consultReplyDraft("token", ""));
        assertThrows(IllegalArgumentException.class,
                () -> service.qualityAnalysis("token", 15));
        assertThrows(IllegalArgumentException.class,
                () -> service.visitStructure("token", "op1", " "));
        assertThrows(IllegalArgumentException.class,
                () -> service.visitStructure("token", "op1", "痛".repeat(4001)));
        assertThrows(IllegalArgumentException.class,
                () -> service.visitStructure("token", null, "疼痛3分"));
        assertThrows(IllegalArgumentException.class,
                () -> service.scheduleExplain("token", "2026-13-01"));
        assertThrows(IllegalArgumentException.class,
                () -> service.scheduleExplain("token", "abc"));
    }
}
