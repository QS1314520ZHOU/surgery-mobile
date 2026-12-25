package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.config.MongoConfig;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.result.DeleteResult;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 性能审计修复回归：N+1 批量化、全表扫描下推、定时清理/索引、
 * 连接与超时上限。全部 mock，不连真实 Mongo/网络。
 */
class PerformanceAuditTest {

    private static final String HEX1 = "64b64c2f4f1a2b3c4d5e6f01";
    private static final String HEX2 = "64b64c2f4f1a2b3c4d5e6f02";

    private Document op(String id) {
        return new Document().append("_id", id)
                .append("status", new Document().append("flag", "scheduled"))
                .append("schedule", new Document().append("flag", "已安排"))
                .append("appliedInfo", new Document());
    }

    @Test
    void buildTimelinesUsesOneBatchQueryNotPerOpFindOne() {
        MongoTemplate ordb = mock(MongoTemplate.class);
        when(ordb.find(any(Query.class), eq(Document.class),
                eq("operFlowTimePojo"))).thenReturn(List.of(
                new Document().append("pid", HEX1)
                        .append("maZuiKaiShiTime", "2026-12-25T01:00:00Z")));
        ProgressService progress = new ProgressService(ordb);
        List<Map<String, Object>> timelines = progress.buildTimelines(
                List.of(op(HEX1), op(HEX2), op("non-hex")));
        assertEquals(3, timelines.size());
        assertEquals(HEX1, timelines.get(0).get("operId"));
        assertEquals(HEX2, timelines.get(1).get("operId"));
        verify(ordb, times(1)).find(any(Query.class), eq(Document.class),
                eq("operFlowTimePojo"));
        verify(ordb, never()).findOne(any(Query.class), eq(Document.class),
                anyString());
        assertEquals(List.of(), progress.buildTimelines(List.of()));
    }

    @Test
    void findOperationsBatchesAndKeepsPriority() {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        // 三级查询依次：ObjectId _id / 字符串 _id / operId 字段
        when(ordb.find(any(Query.class), eq(Document.class), eq("operation")))
                .thenReturn(List.of(new Document()
                        .append("_id", new ObjectId(HEX1))))
                .thenReturn(List.of(new Document().append("_id", "op-str")))
                .thenReturn(List.of(new Document()
                        .append("_id", "other").append("operId", "op-field")));
        PatientService service = new PatientService(ordb, app,
                mock(ProgressService.class), new KnowledgeService(), "123456");
        Map<String, Document> found = service.findOperations(
                List.of(HEX1, "op-str", "op-field", "missing", HEX1, " "));
        assertEquals(3, found.size());
        assertNotNull(found.get(HEX1));
        assertNotNull(found.get("op-str"));
        assertEquals("other", found.get("op-field").getString("_id"));
        verify(ordb, times(3)).find(any(Query.class), eq(Document.class),
                eq("operation"));
        verify(ordb, never()).findOne(any(Query.class), eq(Document.class),
                anyString());
    }

    @Test
    void lastAccessTouchThrottledToFiveMinutes() {
        Instant now = Instant.parse("2026-12-25T02:00:00Z");
        assertFalse(PatientService.shouldTouchLastAccess(
                "2026-12-25T01:59:00Z", now));
        assertTrue(PatientService.shouldTouchLastAccess(
                "2026-12-25T01:54:00Z", now));
        assertTrue(PatientService.shouldTouchLastAccess(null, now));
        assertTrue(PatientService.shouldTouchLastAccess("not-a-time", now));
    }

    @Test
    void staffPatientsBatchLoadsMazuiDan() {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        ProgressService progress = mock(ProgressService.class);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_sessions"))).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三")
                        .append("createdAt", java.time.Instant.now().toString()));
        Document op1 = op(HEX1).append("patient",
                new Document().append("name", "甲"));
        Document op2 = op(HEX2).append("patient",
                new Document().append("name", "乙"));
        when(ordb.find(any(Query.class), eq(Document.class), eq("operation")))
                .thenReturn(List.of(op1, op2));
        when(ordb.find(any(Query.class), eq(Document.class), eq("mazuiDan")))
                .thenReturn(List.of(new Document().append("operId", HEX1)
                        .append("asa", "II").append("mazuiMethod", "全麻")));
        when(progress.buildTimelines(anyList())).thenReturn(List.of(
                Map.of("phaseLabel", "已排班"), Map.of("phaseLabel", "已排班")));
        StaffService service = new StaffService(ordb, app, progress,
                mock(PatientService.class), "");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>)
                service.patients("token", null).get("list");
        assertEquals(2, list.size());
        assertEquals("II", list.get(0).get("asa"));
        assertNull(list.get(1).get("asa"));
        verify(ordb, times(1)).find(any(Query.class), eq(Document.class),
                eq("mazuiDan"));
        verify(ordb, never()).findOne(any(Query.class), eq(Document.class),
                eq("mazuiDan"));
    }

    @Test
    void myCasesPrefiltersAndBatchLoadsMazuiHits() {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        ProgressService progress = mock(ProgressService.class);
        StaffService staffService = mock(StaffService.class);
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三")
                        .append("createdAt", java.time.Instant.now().toString()));
        when(ordb.find(any(Query.class), eq(Document.class), eq("mazuiDan")))
                .thenReturn(List.of(new Document().append("operId", HEX2)));
        Document byName = op(HEX1);
        byName.get("appliedInfo", Document.class)
                .append("applyDoctorName", "张三");
        Document byMazui = op(HEX2);
        Document miss = op("64b64c2f4f1a2b3c4d5e6f03");
        when(ordb.find(any(Query.class), eq(Document.class), eq("operation")))
                .thenReturn(List.of(byName, byMazui, miss));
        when(progress.buildTimelines(anyList())).thenReturn(List.of(
                Map.of("phaseLabel", "已排班"), Map.of("phaseLabel", "已排班")));
        StaffExtrasService extras = new StaffExtrasService(ordb, app, progress,
                staffService, mock(PatientService.class));
        Map<String, Object> out = extras.myCases("token");
        assertEquals(2, out.get("total"));
        verify(ordb, never()).findOne(any(Query.class), eq(Document.class),
                anyString());
        // operation 查询必须带人员预过滤条件，不是近 3 天全量
        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        verify(ordb).find(captor.capture(), eq(Document.class), eq("operation"));
        String queryJson = captor.getValue().getQueryObject().toJson();
        assertTrue(queryJson.contains("appliedInfo.applyDoctorName"), queryJson);
        assertTrue(queryJson.contains("$or"), queryJson);
    }

    @Test
    @SuppressWarnings("unchecked")
    void batchAssignUsesBulkWriteOnce() {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        StaffService staffService = mock(StaffService.class);
        PatientService patientService = mock(PatientService.class);
        MongoCollection<Document> collection = mock(MongoCollection.class);
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三")
                        .append("createdAt", java.time.Instant.now().toString()));
        when(app.getCollection(anyString())).thenReturn(collection);
        when(patientService.findOperations(anyCollection())).thenReturn(Map.of(
                "op1", new Document().append("_id", "op1"),
                "op2", new Document().append("_id", "op2")));
        StaffExtrasService extras = new StaffExtrasService(ordb, app,
                mock(ProgressService.class), staffService, patientService);
        Map<String, Object> out = extras.batchAssignVisits("token",
                Map.of("operIds", List.of("op1", "op2", "nope")));
        assertEquals(2, out.get("assigned"));
        verify(collection, times(1)).bulkWrite(anyList(),
                any(com.mongodb.client.model.BulkWriteOptions.class));
        verify(collection, never()).updateOne(any(Document.class),
                any(Document.class), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void knowledgeCustomEntriesCachedAndInvalidatedOnCreate() {
        MongoTemplate app = mock(MongoTemplate.class);
        MongoCollection<Document> collection = mock(MongoCollection.class);
        when(app.getCollection(anyString())).thenReturn(collection);
        when(app.find(any(Query.class), eq(Document.class),
                eq("knowledge_entries"))).thenReturn(List.of());
        KnowledgeService knowledge = new KnowledgeService(app);
        knowledge.search("禁食");
        knowledge.search("禁饮");
        knowledge.educationItems();
        verify(app, times(1)).find(any(Query.class), eq(Document.class),
                eq("knowledge_entries"));
        knowledge.createEntry("张三", "s1", Map.of(
                "title", "新条目", "body", "正文内容", "stage", "preop"));
        knowledge.search("禁食");
        verify(app, times(2)).find(any(Query.class), eq(Document.class),
                eq("knowledge_entries"));
    }

    @Test
    void mongoSettingsHaveFiniteTimeoutsAndClamp() {
        MongoClientSettings settings = MongoConfig.buildSettings(
                "mongodb://127.0.0.1:27017", 5000, 15000, 5000, 100, 5000);
        assertEquals(5000, settings.getSocketSettings()
                .getConnectTimeout(TimeUnit.MILLISECONDS));
        assertEquals(15000, settings.getSocketSettings()
                .getReadTimeout(TimeUnit.MILLISECONDS));
        assertEquals(5000, settings.getClusterSettings()
                .getServerSelectionTimeout(TimeUnit.MILLISECONDS));
        assertEquals(100, settings.getConnectionPoolSettings().getMaxSize());
        assertEquals(5000, settings.getConnectionPoolSettings()
                .getMaxWaitTime(TimeUnit.MILLISECONDS));
        assertEquals(60, settings.getConnectionPoolSettings()
                .getMaxConnectionIdleTime(TimeUnit.SECONDS));
        // 非法配置钳制：0/负数不变成无限等待，超大值封顶
        MongoClientSettings clamped = MongoConfig.buildSettings(
                "mongodb://127.0.0.1:27017", 0, -1, 999_999, 0, 0);
        assertTrue(clamped.getSocketSettings()
                .getReadTimeout(TimeUnit.MILLISECONDS) > 0);
        assertEquals(120_000, clamped.getClusterSettings()
                .getServerSelectionTimeout(TimeUnit.MILLISECONDS));
        assertEquals(1, clamped.getConnectionPoolSettings().getMaxSize());
    }

    @Test
    void boundedBodyHandlerCompletesAndCancelsOversize() {
        BoundedBodyHandler.Subscriber ok =
                new BoundedBodyHandler.Subscriber(1024);
        Flow.Subscription sub = mock(Flow.Subscription.class);
        ok.onSubscribe(sub);
        ok.onNext(List.of(ByteBuffer.wrap("hello".getBytes())));
        ok.onComplete();
        assertEquals("hello", ok.getBody().toCompletableFuture().join());

        BoundedBodyHandler.Subscriber big =
                new BoundedBodyHandler.Subscriber(1024);
        Flow.Subscription sub2 = mock(Flow.Subscription.class);
        big.onSubscribe(sub2);
        big.onNext(List.of(ByteBuffer.wrap(new byte[2048])));
        assertTrue(big.getBody().toCompletableFuture()
                .isCompletedExceptionally());
        verify(sub2).cancel();
    }

    @Test
    void llmTimeoutClamped() {
        assertEquals(30, LlmService.normalizeTimeout(0));
        assertEquals(30, LlmService.normalizeTimeout(-5));
        assertEquals(10, LlmService.normalizeTimeout(10));
        assertEquals(120, LlmService.normalizeTimeout(3600));
    }

    @Test
    @SuppressWarnings("unchecked")
    void scheduledCleanupDeletesOnlyExpiredTicketsWithGrace() {
        MongoTemplate app = mock(MongoTemplate.class);
        MongoCollection<Document> collection = mock(MongoCollection.class);
        when(app.getCollection(anyString())).thenReturn(collection);
        DeleteResult result = mock(DeleteResult.class);
        when(result.getDeletedCount()).thenReturn(3L);
        when(collection.deleteMany(any(Document.class))).thenReturn(result);
        ScheduledMaintenanceService maintenance =
                new ScheduledMaintenanceService(app);
        long now = 1_800_000_000_000L;
        Map<String, Long> deleted = maintenance.cleanupExpiredTickets(now);
        assertEquals(3L, deleted.get("wechat_bind_tickets"));
        assertEquals(3L, deleted.get("platform_bind_tickets"));
        assertEquals(3L, deleted.get("wechat_phone_tickets"));
        ArgumentCaptor<Document> captor = ArgumentCaptor.forClass(Document.class);
        verify(collection, times(3)).deleteMany(captor.capture());
        Document filter = captor.getAllValues().get(0);
        long cutoff = filter.get("expiresAtMillis", Document.class)
                .getLong("$lt");
        assertEquals(now - ScheduledMaintenanceService.TICKET_GRACE_MILLIS,
                cutoff);
    }

    @Test
    void ensureIndexesContinuesAfterSingleFailure() {
        MongoTemplate app = mock(MongoTemplate.class);
        IndexOperations indexOps = mock(IndexOperations.class);
        when(app.indexOps(anyString())).thenReturn(indexOps);
        when(indexOps.ensureIndex(any()))
                .thenThrow(new RuntimeException("boom"))
                .thenReturn("idx");
        ScheduledMaintenanceService maintenance =
                new ScheduledMaintenanceService(app);
        int total = ScheduledMaintenanceService.indexDefinitions().size();
        assertTrue(total >= 15, "索引清单应覆盖主要查询模式: " + total);
        assertEquals(total - 1, maintenance.ensureIndexes());
        // 只对自有库集合建索引，清单中不含 ORDB 集合
        assertFalse(ScheduledMaintenanceService.indexDefinitions().keySet()
                .stream().anyMatch(k -> k.startsWith("operation|")
                        || k.startsWith("mazuiDan|")
                        || k.startsWith("account|")));
    }

    @Test
    void statsPersonWorkloadPushesTimeFilterAndProjection() {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        ProgressService progress = mock(ProgressService.class);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_sessions"))).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三")
                        .append("createdAt", java.time.Instant.now().toString()));
        when(ordb.find(any(Query.class), eq(Document.class), anyString()))
                .thenReturn(List.of());
        when(app.find(any(Query.class), eq(Document.class), anyString()))
                .thenReturn(List.of());
        when(ordb.count(any(Query.class), anyString())).thenReturn(0L);
        when(progress.dailyVolume(anyInt())).thenReturn(List.of());
        StaffService service = new StaffService(ordb, app, progress,
                mock(PatientService.class), "");
        service.stats("token", 7);
        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        verify(app, atLeastOnce()).find(captor.capture(), eq(Document.class),
                eq("staff_visit_records"));
        Query q = captor.getValue();
        String queryJson = q.getQueryObject().toJson();
        assertTrue(queryJson.contains("$or"), queryJson);
        assertTrue(queryJson.contains("updatedAt"), queryJson);
        assertTrue(queryJson.contains("$gte"), queryJson);
        assertFalse(q.getFieldsObject().isEmpty(),
                "人员工作量查询应带字段投影");
    }
}
