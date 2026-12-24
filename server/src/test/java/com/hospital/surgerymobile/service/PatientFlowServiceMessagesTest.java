package com.hospital.surgerymobile.service;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 患者消息（P05）确定性 ID：mock MongoTemplate，不连真实 Mongo。 */
class PatientFlowServiceMessagesTest {

    private static final Instant PLAN = Instant.parse("2026-12-25T01:30:00Z");

    private MongoTemplate ordb;
    private MongoTemplate app;
    private ProgressService progress;
    private PatientService patientService;
    private PatientFlowService service;

    @BeforeEach
    void setUp() {
        ordb = mock(MongoTemplate.class);
        app = mock(MongoTemplate.class);
        progress = mock(ProgressService.class);
        patientService = mock(PatientService.class);
        when(patientService.requireBinding(anyString()))
                .thenReturn(new Document().append("visitID", "V1")
                        .append("createdAt", "2026-12-24T00:00:00Z"));
        when(app.find(any(Query.class), eq(Document.class), eq("patient_message_reads")))
                .thenReturn(List.of());
        service = new PatientFlowService(ordb, app, progress, patientService);
    }

    private void stubOperation(String phase, String phaseLabel, boolean urgent) {
        Document op = new Document()
                .append("_id", "op1")
                .append("visitID", "V1")
                .append("createTime", "2026-12-24T00:00:00Z")
                .append("schedule", new Document().append("operRoom", "3"))
                .append("appliedInfo", new Document()
                        .append("nishiOper", "腹腔镜胆囊切除术")
                        .append("type", urgent ? "urgent" : "normal"));
        when(ordb.find(any(Query.class), eq(Document.class), eq("operation")))
                .thenReturn(List.of(op));
        Map<String, Object> timeline = new LinkedHashMap<>();
        timeline.put("operId", "op1");
        timeline.put("phase", phase);
        timeline.put("phaseLabel", phaseLabel);
        timeline.put("planTime", PLAN.toString());
        timeline.put("estimatedEndTime", "2026-12-25T03:30:00Z");
        timeline.put("nodes", List.of());
        when(progress.buildTimeline(any(Document.class))).thenReturn(timeline);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> messages() {
        return (List<Map<String, Object>>) service.richMessages("token").get("list");
    }

    private List<String> ids() {
        return messages().stream()
                .map(m -> String.valueOf(m.get("id")))
                .collect(Collectors.toList());
    }

    @Test
    void messageIdsAreDeterministicAcrossRefresh() {
        stubOperation("scheduled", "已排班", false);
        List<String> first = ids();
        List<String> second = ids();
        assertEquals(first, second, "同一状态刷新消息 ID 必须不变，否则已读失效");
        assertTrue(first.contains("op1-schedule-" + PLAN.getEpochSecond()));
        assertTrue(first.contains("op1-progress-scheduled"));
    }

    @Test
    void phaseChangeProducesNewProgressMessageId() {
        stubOperation("scheduled", "已排班", false);
        assertTrue(ids().contains("op1-progress-scheduled"));
        stubOperation("inRoom", "入手术室", false);
        List<String> after = ids();
        assertTrue(after.contains("op1-progress-inRoom"));
        assertFalse(after.contains("op1-progress-scheduled"));
    }

    @Test
    void unscheduledOperationGetsNoScheduleMessage() {
        stubOperation("pending", "待排班", false);
        assertTrue(ids().stream().noneMatch(id -> id.contains("-schedule-")),
                "未排班不应生成排班通知");
    }

    @Test
    void cancelledOperationGetsCancelledMessageOnly() {
        stubOperation("cancelled", "已取消", false);
        List<String> ids = ids();
        assertTrue(ids.contains("op1-progress-cancelled"));
        assertTrue(ids.stream().noneMatch(id -> id.contains("-schedule-")));
    }

    @Test
    void urgentAndPostopMessagesHaveStableIds() {
        stubOperation("done", "已完成", true);
        List<String> ids = ids();
        assertTrue(ids.contains("op1-urgent"));
        assertTrue(ids.contains("op1-postop"));
    }

    @Test
    void readStateMergesAndCountsUnread() {
        stubOperation("scheduled", "已排班", false);
        when(app.find(any(Query.class), eq(Document.class), eq("patient_message_reads")))
                .thenReturn(List.of(new Document()
                        .append("messageId", "op1-progress-scheduled")));
        Map<String, Object> out = service.richMessages("token");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) out.get("list");
        long readCount = list.stream()
                .filter(m -> Boolean.TRUE.equals(m.get("read"))).count();
        assertEquals(1, readCount);
        assertEquals(list.size() - 1, out.get("unreadCount"));
    }

    @Test
    void emptyOperationsFallsBackToWelcomeMessage() {
        when(ordb.find(any(Query.class), eq(Document.class), eq("operation")))
                .thenReturn(List.of());
        List<String> ids = ids();
        assertEquals(List.of("welcome-V1"), ids);
    }
}
