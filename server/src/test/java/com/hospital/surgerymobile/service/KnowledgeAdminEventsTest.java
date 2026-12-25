package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 知识库管理/审核检索过滤 + 实时事件轮询聚合：mock Mongo，不连真实库。 */
class KnowledgeAdminEventsTest {

    private MongoTemplate app;
    private MongoTemplate ordb;
    private MongoCollection<Document> collection;
    private KnowledgeService knowledge;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        app = mock(MongoTemplate.class);
        ordb = mock(MongoTemplate.class);
        collection = mock(MongoCollection.class);
        when(app.getCollection(anyString())).thenReturn(collection);
        knowledge = new KnowledgeService(app);
    }

    private Document custom(String id, String status) {
        return new Document().append("_id", id).append("id", id)
                .append("title", "康复操指导").append("body", "术后康复操每日两次，量力而行。")
                .append("stage", "postop").append("source", "康复科")
                .append("version", "custom-v1").append("keywords", List.of("康复操"))
                .append("reviewStatus", status).append("createdBy", "张三")
                .append("createdAt", "2026-12-24T00:00:00Z")
                .append("updatedAt", "2026-12-24T00:00:00Z");
    }

    private void stubCustom(Document... docs) {
        when(app.find(any(Query.class), eq(Document.class), eq("knowledge_entries")))
                .thenReturn(List.of(docs));
    }

    @Test
    void createEntryPendingAndValidation() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", "康复操指导");
        body.put("body", "术后康复操每日两次。");
        body.put("stage", "postop");
        body.put("keywords", "康复操，活动");
        Map<String, Object> out = knowledge.createEntry("张三", "s1", body);
        assertEquals("pending", out.get("reviewStatus"));
        assertEquals(Boolean.FALSE, out.get("builtin"));
        assertEquals(List.of("康复操", "活动"), out.get("keywords"));
        verify(collection, times(2)).insertOne(any(Document.class)); // 条目 + 审计

        assertThrows(IllegalArgumentException.class,
                () -> knowledge.createEntry("张三", "s1", Map.of("body", "x")));
        assertThrows(IllegalArgumentException.class, () -> knowledge.createEntry(
                "张三", "s1", Map.of("title", "t", "body", "b", "stage", "mars")));
        assertThrows(IllegalArgumentException.class, () -> knowledge.createEntry(
                "张三", "s1", Map.of("title", "t", "body", "x".repeat(5001))));
    }

    @Test
    void listEntriesMergesBuiltinReadonlyAndFilters() {
        stubCustom(custom("c1", "pending"), custom("c2", "approved"),
                custom("c3", "returned"));
        Map<String, Object> all = knowledge.listEntries("all");
        assertEquals(1L, all.get("pendingCount"));
        assertEquals(1L, all.get("approvedCount"));
        assertEquals(1L, all.get("returnedCount"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) all.get("list");
        assertEquals(3 + 15, list.size());
        assertTrue(list.stream().anyMatch(e -> Boolean.TRUE.equals(e.get("builtin"))));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> approved =
                (List<Map<String, Object>>) knowledge.listEntries("approved").get("list");
        assertEquals(1, approved.size());
        assertEquals("c2", approved.get(0).get("id"));

        assertThrows(IllegalArgumentException.class,
                () -> knowledge.listEntries("doing"));
    }

    @Test
    void reviewEntryApprovedReturnedBuiltinAnd404() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("knowledge_entries")))
                .thenReturn(custom("c1", "pending"));
        Map<String, Object> out = knowledge.reviewEntry(
                "c1", "李四", "s2", Map.of("result", "approved"));
        assertEquals("approved", out.get("reviewStatus"));
        assertEquals("李四", out.get("reviewedBy"));
        assertEquals(Boolean.TRUE, out.get("reviewed"));

        assertThrows(IllegalArgumentException.class, () -> knowledge.reviewEntry(
                "preop-fasting", "李四", "s2", Map.of("result", "approved")));
        assertThrows(IllegalArgumentException.class, () -> knowledge.reviewEntry(
                "c1", "李四", "s2", Map.of("result", "pass")));

        when(app.findOne(any(Query.class), eq(Document.class), eq("knowledge_entries")))
                .thenReturn(null);
        ApiException e = assertThrows(ApiException.class, () -> knowledge.reviewEntry(
                "nope", "李四", "s2", Map.of("result", "returned")));
        assertEquals(404, e.getCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void patientSearchExcludesPendingStaffSearchIncludes() {
        stubCustom(custom("c1", "pending"));
        List<Map<String, Object>> patientHits =
                (List<Map<String, Object>>) knowledge.search("康复操").get("list");
        assertTrue(patientHits.stream().noneMatch(h -> "c1".equals(h.get("id"))),
                "pending 自定义条目不应参与患者检索");

        List<Map<String, Object>> staffHits =
                (List<Map<String, Object>>) knowledge.searchForStaff("康复操").get("list");
        Map<String, Object> hit = staffHits.stream()
                .filter(h -> "c1".equals(h.get("id"))).findFirst().orElseThrow();
        assertEquals("pending", hit.get("reviewStatus"));
        assertEquals(Boolean.FALSE, hit.get("builtin"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void approvedCustomSearchableAndAnswerCitesReviewStatus() {
        stubCustom(custom("c2", "approved"));
        List<Map<String, Object>> hits =
                (List<Map<String, Object>>) knowledge.search("康复操").get("list");
        assertEquals("c2", hits.get(0).get("id"));
        assertEquals("approved", hits.get(0).get("reviewStatus"));

        Map<String, Object> answer = knowledge.answerFromKnowledge("康复操怎么做");
        assertNotNull(answer);
        List<Map<String, Object>> sources =
                (List<Map<String, Object>>) answer.get("sources");
        assertEquals("approved", sources.get(0).get("reviewStatus"));
        assertTrue(String.valueOf(answer.get("answer")).contains("已审核"));
    }

    @Test
    void parseSinceDefaultsClamps() {
        Instant now = Instant.parse("2026-12-24T12:00:00Z");
        assertEquals(now.minusMillis(24L * 3600 * 1000),
                RealtimeEventService.parseSince(null, now));
        assertEquals(now, RealtimeEventService.parseSince(
                now.plusSeconds(3600).toEpochMilli(), now));
        assertEquals(now.minusMillis(7L * 24 * 3600 * 1000),
                RealtimeEventService.parseSince(1L, now));
        Instant mid = now.minusSeconds(600);
        assertEquals(mid, RealtimeEventService.parseSince(mid.toEpochMilli(), now));
    }

    @Test
    void sortAndLimitCapsAt50Descending() {
        List<Map<String, Object>> events = new java.util.ArrayList<>();
        for (int i = 0; i < 60; i++) {
            events.add(RealtimeEventService.event("message", "t" + i,
                    Instant.ofEpochSecond(1000 + i).toString(), null, "r" + i));
        }
        List<Map<String, Object>> out = RealtimeEventService.sortAndLimit(events);
        assertEquals(50, out.size());
        assertEquals("t59", out.get(0).get("title"));
    }

    private RealtimeEventService eventService(PatientFlowService flow,
                                              StaffExtrasService extras) {
        PatientService patientService = mock(PatientService.class);
        StaffService staffService = mock(StaffService.class);
        when(patientService.requireBinding(anyString())).thenReturn(
                new Document().append("visitID", "V1").append("name", "王小明"));
        when(staffService.requireStaff(anyString())).thenReturn(
                new Document().append("staffId", "s1").append("trueName", "张三"));
        return new RealtimeEventService(ordb, app, patientService, staffService,
                flow, extras);
    }

    @Test
    @SuppressWarnings("unchecked")
    void patientEventsAggregate() {
        String recent = Instant.now().minusSeconds(60).toString();
        when(app.find(any(Query.class), eq(Document.class), eq("consult_messages")))
                .thenReturn(List.of(new Document().append("id", "m1")
                        .append("status", "replied").append("repliedAt", recent)
                        .append("operId", "op1")));
        when(ordb.find(any(Query.class), eq(Document.class), eq("operation")))
                .thenReturn(List.of(new Document().append("_id", "op1")
                        .append("visitID", "V1")));
        when(app.find(any(Query.class), eq(Document.class), eq("prep_publications")))
                .thenReturn(List.of(new Document().append("_id", "p1")
                        .append("operId", "op1").append("publishedAt", recent)));
        when(app.find(any(Query.class), eq(Document.class), eq("preop_questionnaires")))
                .thenReturn(List.of(new Document().append("_id", "q1")
                        .append("reviewStatus", "need_more")
                        .append("reviewedAt", recent).append("operId", "op1")));
        when(app.find(any(Query.class), eq(Document.class), eq("patient_message_acks")))
                .thenReturn(List.of());
        PatientFlowService flow = mock(PatientFlowService.class);
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("id", "op1-schedule-1");
        msg.put("title", "手术排班通知");
        msg.put("time", recent);
        msg.put("read", false);
        msg.put("operId", "op1");
        when(flow.richMessages(anyString())).thenReturn(
                Map.of("list", List.of(msg), "unreadCount", 1));

        Map<String, Object> out = eventService(flow, mock(StaffExtrasService.class))
                .patientEvents("token", null);
        assertEquals(1, out.get("unreadCount"));
        assertNotNull(out.get("serverTime"));
        List<Map<String, Object>> events =
                (List<Map<String, Object>>) out.get("events");
        assertEquals(4, events.size());
        assertTrue(events.stream().anyMatch(e -> "consult_reply".equals(e.get("type"))));
        assertTrue(events.stream().anyMatch(e -> "prep_published".equals(e.get("type"))));
        assertTrue(events.stream().anyMatch(
                e -> "questionnaire_review".equals(e.get("type"))));
        assertTrue(events.stream().anyMatch(e -> "message".equals(e.get("type"))));
    }

    @Test
    @SuppressWarnings("unchecked")
    void staffEventsAggregate() {
        String recent = Instant.now().minusSeconds(60).toString();
        when(app.find(any(Query.class), eq(Document.class), eq("consult_messages")))
                .thenReturn(List.of(new Document().append("id", "m1")
                        .append("status", "pending").append("createdAt", recent)));
        when(app.find(any(Query.class), eq(Document.class), eq("staff_handovers")))
                .thenReturn(List.of(new Document().append("id", "h1")
                        .append("createdAt", recent).append("confirmedAt", recent)));
        when(app.find(any(Query.class), eq(Document.class), eq("quality_issues")))
                .thenReturn(List.of(new Document().append("id", "q1")
                        .append("createdAt", recent).append("rectifiedAt", recent)
                        .append("reviewedAt", recent).append("status", "closed")));
        when(app.find(any(Query.class), eq(Document.class), eq("staff_task_processes")))
                .thenReturn(List.of(new Document().append("taskId", "t1")
                        .append("status", "pending").append("assignee", "张三")
                        .append("updatedAt", recent)));
        StaffExtrasService extras = mock(StaffExtrasService.class);
        when(extras.notifications(anyString()))
                .thenReturn(Map.of("pendingCount", 3));

        Map<String, Object> out = eventService(mock(PatientFlowService.class), extras)
                .staffEvents("token", null);
        assertEquals(3, out.get("pendingCount"));
        List<Map<String, Object>> events =
                (List<Map<String, Object>>) out.get("events");
        assertTrue(events.stream().anyMatch(e -> "consult".equals(e.get("type"))));
        assertTrue(events.stream().anyMatch(e -> "handover".equals(e.get("type"))));
        assertTrue(events.stream().anyMatch(e -> "quality".equals(e.get("type"))));
        assertTrue(events.stream().anyMatch(e -> "task".equals(e.get("type"))));
    }
}
