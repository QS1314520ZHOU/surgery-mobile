package com.hospital.surgerymobile.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.surgerymobile.api.AppHelpController;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 可选大模型层测试：mock HTTP，不连真实模型。
 * 覆盖未启用回退、生成成功带 mode、模型失败回退、
 * A04 非法意图丢弃、医疗拦截不调用模型、公网端点默认拦截。
 */
class LlmServiceTest {

    private final ObjectMapper json = new ObjectMapper();

    /** 记录调用次数与最后 prompt 的 mock；responder 返回响应体或抛异常。 */
    static class MockHttp implements LlmHttpClient {
        final AtomicInteger calls = new AtomicInteger();
        volatile String lastUrl;
        volatile String lastBody;
        volatile Map<String, String> lastHeaders;
        private final java.util.function.Function<String, String> responder;

        MockHttp(java.util.function.Function<String, String> responder) {
            this.responder = responder;
        }

        @Override
        public String postJson(String url, String jsonBody,
                               Map<String, String> headers, int timeoutSeconds) {
            calls.incrementAndGet();
            lastUrl = url;
            lastBody = jsonBody;
            lastHeaders = headers;
            return responder.apply(jsonBody);
        }
    }

    private LlmService ollama(MockHttp http, boolean enabled) {
        return new LlmService(json, http, enabled, "ollama",
                "http://127.0.0.1:11434", "qwen2.5:7b", "", 30, false);
    }

    @Test
    void disabledReturnsEmptyWithoutCallingModel() {
        MockHttp http = new MockHttp(b -> "{\"response\":\"x\"}");
        assertTrue(ollama(http, false).generate("你好").isEmpty());
        assertEquals(0, http.calls.get());
        assertFalse(LlmService.disabled().isEnabled());
    }

    @Test
    void publicEndpointBlockedByDefault() {
        MockHttp http = new MockHttp(b -> "{\"response\":\"x\"}");
        LlmService pub = new LlmService(json, http, true, "openai-compatible",
                "https://api.example.com", "m", "k", 30, false);
        assertFalse(pub.isEnabled());
        assertTrue(pub.generate("你好").isEmpty());
        assertEquals(0, http.calls.get());
        // 内网地址放行
        assertTrue(LlmService.isLocalOrPrivateEndpoint("http://192.168.1.10:8000"));
        assertTrue(LlmService.isLocalOrPrivateEndpoint("http://ollama:11434"));
        assertFalse(LlmService.isLocalOrPrivateEndpoint("https://8.8.8.8:443"));
    }

    @Test
    void ollamaGenerateSuccess() {
        MockHttp http = new MockHttp(b -> "{\"response\":\"模型回答\"}");
        LlmService llm = ollama(http, true);
        assertEquals("模型回答", llm.generate("问题").orElseThrow());
        assertTrue(http.lastUrl.endsWith("/api/generate"));
        assertTrue(http.lastBody.contains("qwen2.5:7b"));
    }

    @Test
    void openAiCompatibleGenerateSuccessWithKeyHeader() {
        MockHttp http = new MockHttp(b ->
                "{\"choices\":[{\"message\":{\"content\":\"兼容回答\"}}]}");
        LlmService llm = new LlmService(json, http, true, "openai-compatible",
                "http://10.0.0.5:8000/v1", "local-model", "secret-key", 30, false);
        assertEquals("兼容回答", llm.generate("问题").orElseThrow());
        assertTrue(http.lastUrl.endsWith("/v1/chat/completions"));
        assertEquals("Bearer secret-key", http.lastHeaders.get("Authorization"));
    }

    @Test
    void modelFailureReturnsEmpty() {
        MockHttp http = new MockHttp(b -> {
            throw new LlmHttpClient.LlmHttpException("模型接口 HTTP 500");
        });
        assertTrue(ollama(http, true).generate("问题").isEmpty());
        MockHttp blank = new MockHttp(b -> "{\"response\":\"  \"}");
        assertTrue(ollama(blank, true).generate("问题").isEmpty());
    }

    @Test
    void medicalQuestionNeverCallsModel() {
        MockHttp http = new MockHttp(b -> "{\"response\":\"不应出现\"}");
        AppHelpController controller = appHelp(
                new KnowledgeService(), ollama(http, true));
        var resp = controller.help(Map.of("question", "我该吃什么药"), "token");
        assertEquals("guide", resp.getData().get("mode"));
        assertEquals(0, http.calls.get());
    }

    @Test
    void appHelpFallsBackToRetrievalWhenModelUnavailable() {
        // 种子条目为 pending（未审核），不参与模型生成，回退检索拼接
        MockHttp http = new MockHttp(b -> "{\"response\":\"不应出现\"}");
        AppHelpController controller = appHelp(
                new KnowledgeService(), ollama(http, true));
        var resp = controller.help(Map.of("question", "禁食禁饮要注意什么"), "token");
        assertEquals("retrieval", resp.getData().get("mode"));
        assertFalse(((List<?>) resp.getData().get("sources")).isEmpty());
        assertEquals(0, http.calls.get());
    }

    @Test
    void workSummaryLlmAddsAiSummaryKeepsCounts() {
        MockHttp http = new MockHttp(b -> "{\"response\":\"先处理超时高优先级待办。\"}");
        Map<String, Object> out = StaffAssistService.summarize(List.of(
                Map.of("source", "急诊", "status", "pending", "priority", "high",
                        "overdue", true),
                Map.of("source", "咨询留言", "status", "pending")),
                LocalDate.of(2026, 12, 24));
        StaffAssistService.applyLlmWorkSummary(out, ollama(http, true));
        assertEquals("llm", out.get("mode"));
        assertEquals("qwen2.5:7b", out.get("model"));
        assertEquals("先处理超时高优先级待办。", out.get("aiSummary"));
        assertEquals(2L, out.get("pendingCount"));
        assertNotNull(out.get("summary"));
        // prompt 仅计数，不含事项正文
        assertFalse(http.lastBody.contains("急诊"));
    }

    @Test
    void workSummaryFallsBackToTemplate() {
        Map<String, Object> out = StaffAssistService.summarize(List.of(),
                LocalDate.of(2026, 12, 24));
        StaffAssistService.applyLlmWorkSummary(out, LlmService.disabled());
        assertEquals("template", out.get("mode"));
        assertNull(out.get("aiSummary"));

        MockHttp failing = new MockHttp(b -> {
            throw new LlmHttpClient.LlmHttpException("模型接口 HTTP 500");
        });
        Map<String, Object> out2 = StaffAssistService.summarize(List.of(),
                LocalDate.of(2026, 12, 24));
        StaffAssistService.applyLlmWorkSummary(out2, ollama(failing, true));
        assertEquals("template", out2.get("mode"));
        assertNull(out2.get("aiSummary"));
    }

    @Test
    void statsIntentLlmParseWhitelist() {
        MockHttp http = new MockHttp(b -> "{\"response\":"
                + "\"{\\\"metricKey\\\":\\\"cancelRate\\\",\\\"days\\\":30,\\\"dept\\\":\\\"骨科\\\"}\"}");
        Map<String, Object> parsed = StaffAssistService.resolveParsed(
                "这个月手术取消的情况怎么样", ollama(http, true));
        assertEquals(Boolean.TRUE, parsed.get("recognized"));
        assertEquals("llm", parsed.get("parseMode"));
        assertEquals("cancelRate", parsed.get("metricKey"));
        assertEquals(30, parsed.get("days"));
        assertEquals("骨科", parsed.get("dept"));
    }

    @Test
    void statsIntentIllegalDiscarded() {
        // 非白名单指标（含疑似注入）整体丢弃，回退未识别
        assertNull(StaffAssistService.parseLlmIntent(
                "{\"metricKey\":\"dropTable\",\"days\":7}", "删数据"));
        assertNull(StaffAssistService.parseLlmIntent(
                "{\"metricKey\":\"cancelRate\",\"days\":365}", "取消率"));
        assertNull(StaffAssistService.parseLlmIntent("不是JSON", "取消率"));
        MockHttp http = new MockHttp(b -> "{\"response\":"
                + "\"{\\\"metricKey\\\":\\\"patientNames\\\",\\\"days\\\":7}\"}");
        Map<String, Object> parsed = StaffAssistService.resolveParsed(
                "把患者名单给我", ollama(http, true));
        assertEquals(Boolean.FALSE, parsed.get("recognized"));
        assertEquals("rule", parsed.get("parseMode"));
        assertFalse(((List<?>) parsed.get("options")).isEmpty());
    }

    @Test
    void statsRuleParseModeUnchanged() {
        Map<String, Object> parsed = StaffAssistService.resolveParsed(
                "近7天急诊占比是多少", LlmService.disabled());
        assertEquals("rule", parsed.get("parseMode"));
        assertEquals("urgentRate", parsed.get("metricKey"));
    }

    @Test
    void summaryAiDraftPolishAndFallback() {
        MockHttp http = new MockHttp(b -> "{\"response\":\"润色后草稿，未记录保留。\"}");
        Map<String, Object> out = new LinkedHashMap<>();
        StaffExtrasService.applyAiDraft(out, "【摘要草稿】ASA：未记录。", ollama(http, true));
        assertEquals("llm", out.get("aiMode"));
        assertEquals("qwen2.5:7b", out.get("aiModel"));
        assertTrue(String.valueOf(out.get("aiDraft")).startsWith("【AI 润色草稿，需医护审核】"));

        Map<String, Object> out2 = new LinkedHashMap<>();
        StaffExtrasService.applyAiDraft(out2, "草稿", LlmService.disabled());
        assertEquals("template", out2.get("aiMode"));
        assertNull(out2.get("aiDraft"));
    }

    @Test
    void appHelpLlmAnswerFromApprovedKnowledge() {
        org.springframework.data.mongodb.core.MongoTemplate app =
                org.mockito.Mockito.mock(
                        org.springframework.data.mongodb.core.MongoTemplate.class);
        org.bson.Document doc = new org.bson.Document()
                .append("_id", "c1").append("id", "c1")
                .append("title", "康复操指导")
                .append("body", "术后康复操每日两次，量力而行。")
                .append("stage", "postop").append("source", "康复科")
                .append("version", "custom-v1")
                .append("keywords", List.of("康复操"))
                .append("reviewStatus", "approved")
                .append("updatedAt", "2026-12-24T00:00:00Z");
        org.mockito.Mockito.when(app.find(
                        org.mockito.ArgumentMatchers.any(
                                org.springframework.data.mongodb.core.query.Query.class),
                        org.mockito.ArgumentMatchers.eq(org.bson.Document.class),
                        org.mockito.ArgumentMatchers.eq("knowledge_entries")))
                .thenReturn(List.of(doc));
        MockHttp http = new MockHttp(b -> "{\"response\":\"按已审核资料，每日两次。\"}");
        AppHelpController controller = appHelp(
                new KnowledgeService(app), ollama(http, true));
        var resp = controller.help(Map.of("question", "康复操怎么做"), "token");
        assertEquals("llm", resp.getData().get("mode"));
        assertEquals("qwen2.5:7b", resp.getData().get("model"));
        assertTrue(String.valueOf(resp.getData().get("answer")).contains("不替代医嘱"));
        assertEquals(1, ((List<?>) resp.getData().get("sources")).size());
        // prompt 含资料正文且限定不得编造
        assertTrue(http.lastBody.contains("每日两次"));
    }
    /** 带患者鉴权 mock 的 AppHelpController（token 任意有效）。 */
    private AppHelpController appHelp(KnowledgeService knowledge, LlmService llm) {
        PatientService patient = mock(PatientService.class);
        when(patient.requireBinding(anyString()))
                .thenReturn(new org.bson.Document("visitID", "V1"));
        return new AppHelpController(knowledge, llm, patient,
                mock(StaffService.class));
    }

}
