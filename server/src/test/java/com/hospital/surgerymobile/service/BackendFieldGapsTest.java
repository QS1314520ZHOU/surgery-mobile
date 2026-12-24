package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** S04/S06/S08/S11 后端字段缺口补齐：mock Mongo，不连真实库。 */
class BackendFieldGapsTest {

    private MongoTemplate app;
    private PatientService patientService;
    private StaffService staffService;
    private MongoCollection<Document> collection;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        app = mock(MongoTemplate.class);
        patientService = mock(PatientService.class);
        staffService = mock(StaffService.class);
        collection = mock(MongoCollection.class);
        when(patientService.requireBinding(anyString()))
                .thenReturn(new Document().append("visitID", "V1")
                        .append("name", "王小明"));
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三"));
        when(patientService.findOperation(anyString())).thenReturn(new Document()
                .append("_id", "0123456789abcdef01234567")
                .append("visitID", "V1"));
        when(app.getCollection(anyString())).thenReturn(collection);
        when(app.find(any(Query.class), eq(Document.class), anyString()))
                .thenReturn(List.of());
    }

    // ---------- S04 文书更新时间 ----------

    @Test
    void documentTimesPreferUpdateFieldsAndFormat() {
        Document doc = new Document()
                .append("createTime", Date.from(Instant.parse("2026-12-20T00:00:00Z")))
                .append("lastEditTime", "2026-12-24 10:30:00");
        Map<String, Object> times = StaffWorkbenchService.documentTimes(doc);
        assertEquals("lastEditTime", times.get("updatedAtField"));
        assertNotNull(times.get("updatedAt"));
        assertEquals("2026-12-20T00:00:00Z", times.get("createdAt"));

        Document epoch = new Document().append("updateTime", 1766534400L);
        assertEquals("updateTime",
                StaffWorkbenchService.documentTimes(epoch).get("updatedAtField"));
        assertNotNull(StaffWorkbenchService.documentTimes(epoch).get("updatedAt"));
    }

    @Test
    void documentTimesMissingIsNullNotInferred() {
        Map<String, Object> times = StaffWorkbenchService.documentTimes(
                new Document().append("asa", "II"));
        assertNull(times.get("updatedAt"));
        assertNull(times.get("updatedAtField"));
        assertNull(times.get("createdAt"));
        assertNull(StaffWorkbenchService.documentTimes(null).get("updatedAt"));
        // 只有创建时间时注明字段，不冒充编辑时间
        Map<String, Object> onlyCreate = StaffWorkbenchService.documentTimes(
                new Document().append("createTime", "2026-12-24T01:00:00Z"));
        assertEquals("createTime", onlyCreate.get("updatedAtField"));
        assertEquals("2026-12-24T01:00:00Z", onlyCreate.get("updatedAt"));
    }

    // ---------- S06 准备历史版本 ----------

    @Test
    @SuppressWarnings("unchecked")
    void prepPublicationHistoryWithPerVersionAck() {
        BusinessLoopService service =
                new BusinessLoopService(app, patientService, staffService);
        Document v2 = new Document().append("operId", "0123456789abcdef01234567")
                .append("version", 2).append("publishedBy", "李四")
                .append("publishedAt", "2026-12-24T02:00:00Z")
                .append("items", List.of(new Document().append("title", "禁食")));
        Document v1 = new Document().append("operId", "0123456789abcdef01234567")
                .append("version", 1).append("publishedBy", "张三")
                .append("publishedAt", "2026-12-23T02:00:00Z")
                .append("items", List.of(new Document().append("title", "禁饮")));
        when(app.find(any(Query.class), eq(Document.class), eq("prep_publications")))
                .thenReturn(List.of(v2, v1));
        when(app.find(any(Query.class), eq(Document.class),
                eq("prep_acknowledgements")))
                .thenReturn(List.of(new Document()
                        .append("publicationVersion", 1)
                        .append("ackedAt", "2026-12-23T03:00:00Z")));
        Map<String, Object> out = service.prepPublication(
                "token", "0123456789abcdef01234567");
        // 旧字段兼容
        assertEquals(2, out.get("version"));
        assertEquals("李四", out.get("publishedBy"));
        List<Map<String, Object>> history =
                (List<Map<String, Object>>) out.get("history");
        assertEquals(2, history.size());
        assertEquals("pending", history.get(0).get("patientAckStatus"));
        assertNull(history.get(0).get("patientAckAt"));
        assertEquals(1, history.get(0).get("unreadCount"));
        assertEquals("acknowledged", history.get(1).get("patientAckStatus"));
        assertEquals("2026-12-23T03:00:00Z", history.get(1).get("patientAckAt"));
        assertEquals(history.get(0), out.get("current"));
    }

    @Test
    void parsePublicationVersionValidation() {
        assertNull(PatientFlowService.parsePublicationVersion(null));
        assertNull(PatientFlowService.parsePublicationVersion(Map.of()));
        assertEquals(3, PatientFlowService.parsePublicationVersion(
                Map.of("publishedVersion", 3)));
        assertEquals(2, PatientFlowService.parsePublicationVersion(
                Map.of("publicationVersion", "2")));
        assertThrows(IllegalArgumentException.class,
                () -> PatientFlowService.parsePublicationVersion(
                        Map.of("publishedVersion", "abc")));
        assertThrows(IllegalArgumentException.class,
                () -> PatientFlowService.parsePublicationVersion(
                        Map.of("publishedVersion", 0)));
    }

    // ---------- S08 转人工 ----------

    private Document consult(String status, String transferStatus) {
        return new Document().append("id", "c1").append("visitID", "V1")
                .append("content", "问题").append("status", status)
                .append("transferStatus", transferStatus)
                .append("createdAt", "2026-12-24T00:00:00Z");
    }

    @Test
    void consultTransferAndResolveStateMachine() {
        QualityConsultService service =
                new QualityConsultService(app, patientService, staffService);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("consult_messages"))).thenReturn(consult("pending", "none"));
        Map<String, Object> transferred = service.transferConsultMessage(
                "token", "c1", Map.of("note", "超出咨询范围，转病房人工"));
        assertEquals("transferred", transferred.get("transferStatus"));
        assertEquals("张三", transferred.get("transferredBy"));
        assertNotNull(transferred.get("transferredAt"));
        assertEquals("超出咨询范围，转病房人工", transferred.get("transferNote"));

        when(app.findOne(any(Query.class), eq(Document.class),
                eq("consult_messages")))
                .thenReturn(consult("pending", "transferred")
                        .append("transferredBy", "张三")
                        .append("transferredAt", "2026-12-24T01:00:00Z"));
        Map<String, Object> resolved = service.resolveConsultTransfer(
                "token", "c1", Map.of("note", "已电话处理"));
        assertEquals("resolved", resolved.get("transferStatus"));
        assertEquals("张三", resolved.get("transferResolvedBy"));
        assertNotNull(resolved.get("transferResolvedAt"));
    }

    @Test
    void consultTransferRejectsInvalidStates() {
        QualityConsultService service =
                new QualityConsultService(app, patientService, staffService);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("consult_messages"))).thenReturn(consult("replied", "none"));
        assertThrows(IllegalArgumentException.class,
                () -> service.transferConsultMessage("token", "c1", Map.of()));
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("consult_messages"))).thenReturn(consult("pending", "none"));
        assertThrows(IllegalArgumentException.class,
                () -> service.resolveConsultTransfer("token", "c1", Map.of()));
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("consult_messages"))).thenReturn(null);
        ApiException e = assertThrows(ApiException.class,
                () -> service.transferConsultMessage("token", "nope", Map.of()));
        assertEquals(404, e.getCode());
        // 旧数据无 transferStatus 字段时视图如实给 none
        assertEquals("none", QualityConsultService.consultView(
                new Document().append("id", "x"), true).get("transferStatus"));
    }

    @Test
    void staffConsultListTransferredFilterAndCounts() {
        QualityConsultService service =
                new QualityConsultService(app, patientService, staffService);
        when(app.find(any(Query.class), eq(Document.class), eq("consult_messages")))
                .thenReturn(List.of(consult("pending", "transferred")));
        when(app.count(any(Query.class), eq("consult_messages")))
                .thenReturn(2L, 1L);
        Map<String, Object> out = service.staffConsultMessages("token", "transferred");
        assertEquals(2L, out.get("pendingCount"));
        assertEquals(1L, out.get("transferredCount"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) out.get("list");
        assertEquals("transferred", list.get(0).get("transferStatus"));
        assertThrows(IllegalArgumentException.class,
                () -> service.staffConsultMessages("token", "doing"));
    }

    // ---------- S11 人员工作量 ----------

    @Test
    void personWorkloadAggregatesAttributableRecordsInPeriod() {
        Instant from = Instant.parse("2026-12-18T00:00:00Z");
        Instant to = Instant.parse("2026-12-25T00:00:00Z");
        List<Map<String, Object>> rows = StaffService.aggregatePersonWorkload(
                List.of(new Document().append("assignee", "张三")
                                .append("updatedAt", "2026-12-24T01:00:00Z")
                                .append("status", "done")
                                .append("visitedBy", "张三")
                                .append("visitedAt", "2026-12-24T02:00:00Z"),
                        new Document().append("assignee", "李四")
                                .append("updatedAt", "2026-12-01T01:00:00Z")),
                List.of(new Document().append("status", "processed")
                        .append("processedBy", "张三").append("staffId", "s1")
                        .append("processedAt", "2026-12-24T03:00:00Z")
                        .append("claimedBy", "张三")
                        .append("claimedAt", "2026-12-24T02:30:00Z")),
                List.of(new Document().append("checked", true)
                                .append("staffName", "张三").append("staffId", "s1")
                                .append("updatedAt", "2026-12-24T04:00:00Z"),
                        new Document().append("checked", false)
                                .append("staffName", "王五")
                                .append("updatedAt", "2026-12-24T04:00:00Z")),
                List.of(new Document().append("status", "confirmed")
                        .append("confirmedBy", "张三")
                        .append("confirmedAt", "2026-12-24T05:00:00Z")),
                List.of(new Document().append("repliedBy", "李四")
                        .append("repliedAt", "2026-12-24T06:00:00Z")),
                List.of(new Document().append("publishedBy", "张三")
                        .append("staffId", "s1")
                        .append("publishedAt", "2026-12-24T07:00:00Z")),
                from, to);
        assertEquals(2, rows.size());
        Map<String, Object> zhang = rows.get(0);
        assertEquals("张三", zhang.get("staffName"));
        assertEquals("s1", zhang.get("staffId"));
        assertEquals(1L, zhang.get("visitAssigned"));
        assertEquals(1L, zhang.get("visitCompleted"));
        assertEquals(1L, zhang.get("taskProcessed"));
        assertEquals(1L, zhang.get("checkConfirmed"));
        assertEquals(1L, zhang.get("handoverConfirmed"));
        assertEquals(1L, zhang.get("prepPublished"));
        assertEquals(7L, zhang.get("total"));
        assertEquals("李四", rows.get(1).get("staffName"));
        assertEquals(1L, rows.get(1).get("total")); // 周期外分配不计
    }

    @Test
    @SuppressWarnings("unchecked")
    void personWorkloadEmptyReturnsEmptyListWithNote() {
        Map<String, Object> w = StaffService.workload(List.of(), Map.of(), List.of());
        Map<String, Object> person = (Map<String, Object>) w.get("byPerson");
        assertEquals(Boolean.FALSE, person.get("available"));
        assertEquals(List.of(), person.get("list"));
        assertTrue(String.valueOf(person.get("note")).contains("不推算"));
        assertTrue(StaffService.aggregatePersonWorkload(
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                Instant.parse("2026-12-18T00:00:00Z"),
                Instant.parse("2026-12-25T00:00:00Z")).isEmpty());
    }
}
