package com.hospital.surgerymobile.service;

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

/** 统一待办认领/转交、完整性判定、消息 ack 幂等：mock Mongo 不连真实库。 */
class BusinessLoopTasksTest {

    private MongoTemplate ordb;
    private MongoTemplate app;
    private ProgressService progress;
    private StaffService staffService;
    private PatientService patientService;
    private MongoCollection<Document> collection;
    private StaffExtrasService staffExtras;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ordb = mock(MongoTemplate.class);
        app = mock(MongoTemplate.class);
        progress = mock(ProgressService.class);
        staffService = mock(StaffService.class);
        patientService = mock(PatientService.class);
        collection = mock(MongoCollection.class);
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三"));
        when(app.getCollection(anyString())).thenReturn(collection);
        staffExtras = new StaffExtrasService(ordb, app, progress, staffService, patientService);
    }

    @Test
    void dueAtRulesBySource() {
        Instant basis = Instant.parse("2026-12-25T00:00:00Z");
        assertEquals(basis.plusSeconds(2 * 3600), StaffExtrasService.dueAtFor("急诊", basis));
        assertEquals(basis, StaffExtrasService.dueAtFor("术前核查", basis));
        assertEquals(basis, StaffExtrasService.dueAtFor("资料完整性", basis));
        assertEquals(basis.plusSeconds(3 * 24 * 3600),
                StaffExtrasService.dueAtFor("术后访视", basis));
        assertEquals(basis.plusSeconds(12 * 3600),
                StaffExtrasService.dueAtFor("交接班", basis));
        assertEquals(basis.plusSeconds(24 * 3600),
                StaffExtrasService.dueAtFor("今日排班", basis));
        assertNull(StaffExtrasService.dueAtFor("急诊", null));
    }

    @Test
    void claimSetsProcessingAndAssignee() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_task_processes")))
                .thenReturn(null);
        Map<String, Object> out = staffExtras.claimNotification("token", "staff-check-op1");
        assertEquals("processing", out.get("status"));
        assertEquals("张三", out.get("claimedBy"));
        assertEquals("张三", out.get("assignee"));
        assertNotNull(out.get("claimedAt"));
    }

    @Test
    void claimDoesNotReopenProcessed() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_task_processes")))
                .thenReturn(new Document()
                        .append("taskId", "staff-check-op1")
                        .append("status", "processed")
                        .append("processedBy", "李四")
                        .append("processedAt", "2026-12-24T00:00:00Z"));
        Map<String, Object> out = staffExtras.claimNotification("token", "staff-check-op1");
        assertEquals("processed", out.get("status"));
        assertEquals("李四", out.get("processedBy"));
        verify(collection, never()).updateOne(any(Document.class), any(Document.class), any());
    }

    @Test
    void transferValidatesReceiverAndProcessed() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_task_processes")))
                .thenReturn(null);
        assertThrows(IllegalArgumentException.class,
                () -> staffExtras.transferNotification("token", "staff-check-op1", Map.of()));
        Map<String, Object> out = staffExtras.transferNotification(
                "token", "staff-check-op1", Map.of("toStaff", "李四"));
        assertEquals("pending", out.get("status"));
        assertEquals("李四", out.get("assignee"));
        assertEquals("张三", out.get("transferredFrom"));

        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_task_processes")))
                .thenReturn(new Document()
                        .append("taskId", "staff-check-op1")
                        .append("status", "processed")
                        .append("processedAt", "2026-12-24T00:00:00Z"));
        assertThrows(IllegalArgumentException.class, () -> staffExtras.transferNotification(
                "token", "staff-check-op1", Map.of("toStaff", "王五")));
    }

    @Test
    void processAfterClaimKeepsIdempotent() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_task_processes")))
                .thenReturn(new Document()
                        .append("taskId", "staff-check-op1")
                        .append("status", "processing")
                        .append("claimedBy", "张三")
                        .append("claimedAt", "2026-12-24T00:00:00Z"));
        Map<String, Object> out = staffExtras.processNotification("token", "staff-check-op1", null);
        assertEquals("processed", out.get("status"));
        verify(collection).updateOne(any(Document.class), any(Document.class), any());
    }

    @Test
    void completenessAllOk() {
        Map<String, Document> docs = new LinkedHashMap<>();
        docs.put("mazuiDan", new Document()
                .append("asa", "II").append("shuQianJinShi", "禁食 8 小时")
                .append("mazuiMethod", "全身麻醉"));
        docs.put("shuQianDan", new Document());
        docs.put("fuSuDan", new Document());
        docs.put("shuHouZhenTongPeiFang", new Document());
        List<Map<String, Object>> items = StaffExtrasService.completenessItems(
                "2026-12-25T01:30:00Z", "3", "胆囊结石", "全身麻醉",
                "0123456789abcdef01234567", docs, 6, true, "reviewed");
        Map<String, Object> out = StaffExtrasService.completenessOut(
                "0123456789abcdef01234567", items);
        assertEquals(9, out.get("total"));
        assertEquals(9, out.get("okCount"));
        assertEquals(List.of(), out.get("missing"));
    }

    @Test
    void completenessMissingAndUnknown() {
        List<Map<String, Object>> items = StaffExtrasService.completenessItems(
                null, null, null, null,
                "0123456789abcdef01234567", Map.of(), 2, false, null);
        Map<String, Object> out = StaffExtrasService.completenessOut(
                "0123456789abcdef01234567", items);
        assertEquals(0, out.get("okCount"));
        @SuppressWarnings("unchecked")
        List<String> missing = (List<String>) out.get("missing");
        assertEquals(9, missing.size());
        // 无麻醉单时 ASA/禁食为 unknown，不冒充 missing 结论
        assertEquals("unknown", items.get(3).get("status"));
        assertEquals("unknown", items.get(4).get("status"));
        assertEquals("missing", items.get(5).get("status")); // 四类文书 0/4
        assertEquals("已确认 2/6 项", items.get(6).get("detail"));
    }

    @Test
    void messageAckIdempotentPreservesFirstTime() {
        PatientFlowService flow = new PatientFlowService(ordb, app, progress, patientService);
        when(patientService.requireBinding(anyString()))
                .thenReturn(new Document().append("visitID", "V1"));
        when(app.findOne(any(Query.class), eq(Document.class), eq("patient_message_acks")))
                .thenReturn(new Document()
                        .append("visitID", "V1")
                        .append("messageId", "op1-schedule-1")
                        .append("ackedAt", "2026-12-24T08:00:00Z"));
        Map<String, Object> out = flow.ackMessage("token", "op1-schedule-1");
        assertEquals(true, out.get("ok"));
        assertEquals("2026-12-24T08:00:00Z", out.get("ackedAt"));
        // 已有回执时只补已读，不重复写 ack/审计
        verify(collection, times(1)).updateOne(any(Document.class), any(Document.class), any());
        verify(collection, never()).insertOne(any(Document.class));
    }

    @Test
    void scheduleMessageNeedAckFlag() {
        PatientFlowService flow = new PatientFlowService(ordb, app, progress, patientService);
        when(patientService.requireBinding(anyString()))
                .thenReturn(new Document().append("visitID", "V1")
                        .append("createdAt", "2026-12-24T00:00:00Z"));
        Document op = new Document()
                .append("_id", "op1")
                .append("visitID", "V1")
                .append("createTime", "2026-12-24T00:00:00Z")
                .append("schedule", new Document().append("operRoom", "3"))
                .append("appliedInfo", new Document()
                        .append("nishiOper", "腹腔镜胆囊切除术")
                        .append("type", "normal"));
        when(ordb.find(any(Query.class), eq(Document.class), eq("operation")))
                .thenReturn(List.of(op));
        Map<String, Object> timeline = new LinkedHashMap<>();
        timeline.put("operId", "op1");
        timeline.put("phase", "scheduled");
        timeline.put("phaseLabel", "已排班");
        timeline.put("planTime", "2026-12-25T01:30:00Z");
        timeline.put("nodes", List.of());
        when(progress.buildTimelines(anyList())).thenReturn(List.of(timeline));
        when(app.find(any(Query.class), eq(Document.class), eq("patient_message_reads")))
                .thenReturn(List.of());
        when(app.find(any(Query.class), eq(Document.class), eq("patient_message_acks")))
                .thenReturn(List.of(new Document()
                        .append("messageId", "op1-schedule-1798162200")
                        .append("ackedAt", "2026-12-24T09:00:00Z")));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list =
                (List<Map<String, Object>>) flow.richMessages("token").get("list");
        Map<String, Object> schedule = list.stream()
                .filter(m -> "schedule".equals(m.get("type"))).findFirst().orElseThrow();
        assertEquals(true, schedule.get("needAck"));
        assertEquals("2026-12-24T09:00:00Z", schedule.get("ackedAt"));
        assertEquals(true, schedule.get("read"));
        Map<String, Object> progressMsg = list.stream()
                .filter(m -> "progress".equals(m.get("type"))).findFirst().orElseThrow();
        assertEquals(false, progressMsg.get("needAck"));
    }
}
