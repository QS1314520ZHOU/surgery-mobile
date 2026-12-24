package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 剩余清单：利用率周转/趋势、交接逐项确认与工号、批量分配、摘要审核。 */
class RemainingListTest {

    private MongoTemplate ordb;
    private MongoTemplate app;
    private ProgressService progress;
    private StaffService staffService;
    private PatientService patientService;
    private MongoCollection<Document> collection;
    private StaffExtrasService extras;
    private StaffHandoverService handovers;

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
                .append("staffId", "s2").append("trueName", "李四"));
        when(app.getCollection(anyString())).thenReturn(collection);
        extras = new StaffExtrasService(ordb, app, progress, staffService, patientService);
        handovers = new StaffHandoverService(app, staffService);
    }

    private Document op(String id, String room, String planIso, boolean urgent,
                        String flag) {
        Document schedule = new Document().append("operRoom", room)
                .append("flag", flag);
        if (planIso != null) {
            schedule.append("planTime", Date.from(Instant.parse(planIso)));
        }
        return new Document().append("_id", id)
                .append("schedule", schedule)
                .append("appliedInfo", new Document()
                        .append("type", urgent ? "urgent" : "normal"));
    }

    @Test
    void roomUtilizationGapsMeanMedianAndInsufficientSamples() {
        List<Document> ops = List.of(
                op("a", "3间", "2026-12-24T01:00:00Z", false, "已安排"),
                op("b", "3间", "2026-12-24T03:00:00Z", false, "已安排"),
                op("c", "3间", "2026-12-24T06:00:00Z", false, "已安排"),
                op("d", "3间", "2026-12-24T07:00:00Z", false, "已取消"),
                op("e", "5间", "2026-12-24T02:00:00Z", false, "已安排"),
                op("f", "5间", "2026-12-24T04:00:00Z", false, "已安排"));
        List<Map<String, Object>> rooms = StaffService.roomUtilization(ops);
        Map<String, Object> room3 = rooms.get(0);
        assertEquals("3间", room3.get("room"));
        assertEquals(3L, room3.get("count"));
        assertEquals(2, room3.get("turnoverSamples"));
        assertEquals(150.0, room3.get("avgTurnoverMinutes"));
        assertEquals(150.0, room3.get("medianTurnoverMinutes"));
        assertTrue(String.valueOf(room3.get("definition")).contains("计划时间间隔"));
        Map<String, Object> room5 = rooms.get(1);
        assertEquals(1, room5.get("turnoverSamples"));
        assertNull(room5.get("avgTurnoverMinutes"));
        assertNull(room5.get("medianTurnoverMinutes"));
    }

    @Test
    void turnoverGapsFiltersOutOfRange() {
        List<Double> gaps = StaffService.turnoverGapsMinutes(List.of(
                Instant.parse("2026-12-24T00:00:00Z"),
                Instant.parse("2026-12-24T00:00:00Z"),
                Instant.parse("2026-12-25T01:00:00Z"),
                Instant.parse("2026-12-25T02:30:00Z")));
        assertEquals(List.of(90.0), gaps);
    }

    @Test
    void dailyTrendRatesAndNullDenominator() {
        // Asia/Shanghai: 01:00Z = 09:00 当地
        List<Document> ops = List.of(
                op("a", "3间", "2026-12-23T01:00:00Z", true, "已安排"),
                op("b", "3间", "2026-12-23T03:00:00Z", false, "已安排"),
                op("c", "3间", "2026-12-24T01:00:00Z", false, "已安排"));
        List<Map<String, Object>> trend = StaffService.dailyTrend(
                ops, Set.of("a", "c"), LocalDate.parse("2026-12-23"), 3);
        assertEquals(3, trend.size());
        assertEquals(50.0, trend.get(0).get("urgentRate"));
        assertEquals(50.0, trend.get(0).get("documentRate"));
        assertEquals(0.0, trend.get(1).get("urgentRate"));
        assertEquals(100.0, trend.get(1).get("documentRate"));
        assertEquals(0L, trend.get(2).get("count"));
        assertNull(trend.get(2).get("urgentRate"));
        assertNull(trend.get(2).get("documentRate"));
    }

    private Document handoverDoc() {
        List<Document> items = new ArrayList<>();
        items.add(new Document().append("title", "事项一").append("priority", "high")
                .append("confirmedBy", null).append("confirmedAt", null));
        items.add(new Document().append("title", "事项二").append("priority", "normal"));
        return new Document().append("id", "h1")
                .append("fromStaff", "张三").append("toStaff", "王五")
                .append("toStaffId", "s2").append("status", "pending")
                .append("items", items);
    }

    @Test
    void confirmItemByStaffIdAndAllConfirmedAutoClose() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_handovers")))
                .thenReturn(handoverDoc());
        // 接收人姓名是王五，但工号 s2 命中当前医护李四
        Map<String, Object> first = handovers.confirmItem("token", "h1", 0);
        assertEquals(1L, first.get("confirmedItemCount"));
        assertEquals("pending", first.get("status"));
        assertEquals("李四", first.get("itemConfirmedBy"));

        Document doc2 = handoverDoc();
        @SuppressWarnings("unchecked")
        List<Document> items2 = (List<Document>) doc2.get("items");
        items2.get(0).append("confirmedBy", "李四")
                .append("confirmedAt", "2026-12-24T00:00:00Z");
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_handovers")))
                .thenReturn(doc2);
        Map<String, Object> second = handovers.confirmItem("token", "h1", 1);
        assertEquals(2L, second.get("confirmedItemCount"));
        assertEquals("confirmed", second.get("status"));
        assertNotNull(second.get("confirmedAt"));
    }

    @Test
    void confirmItemIdempotentBoundsAndReceiver() {
        Document doc = handoverDoc();
        @SuppressWarnings("unchecked")
        List<Document> items = (List<Document>) doc.get("items");
        items.get(0).append("confirmedBy", "李四")
                .append("confirmedAt", "2026-12-24T00:00:00Z");
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_handovers")))
                .thenReturn(doc);
        Map<String, Object> again = handovers.confirmItem("token", "h1", 0);
        assertEquals("2026-12-24T00:00:00Z", again.get("itemConfirmedAt"));
        assertThrows(IllegalArgumentException.class,
                () -> handovers.confirmItem("token", "h1", 5));

        Document other = handoverDoc().append("toStaffId", "s9");
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_handovers")))
                .thenReturn(other);
        ApiException e = assertThrows(ApiException.class,
                () -> handovers.confirmItem("token", "h1", 0));
        assertEquals(403, e.getCode());
    }

    @Test
    void createHandoverWithToStaffId() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("toStaff", "王五");
        body.put("toStaffId", "s2");
        body.put("items", List.of(Map.of("title", "事项")));
        Map<String, Object> out = handovers.create("token", body);
        assertEquals("pending", out.get("status"));
        Map<String, Object> bad = new LinkedHashMap<>(body);
        bad.put("toStaffId", "x".repeat(65));
        assertThrows(IllegalArgumentException.class, () -> handovers.create("token", bad));
    }

    @Test
    void batchAssignSkipsUnknownAndDuplicates() {
        when(patientService.findOperation("op1")).thenReturn(
                new Document().append("_id", "op1"));
        when(patientService.findOperation("op2")).thenReturn(
                new Document().append("_id", "op2"));
        when(patientService.findOperation("nope")).thenReturn(null);
        Map<String, Object> out = extras.batchAssignVisits("token",
                Map.of("operIds", List.of("op1", "op2", "nope", "op1"),
                        "assignee", "赵六"));
        assertEquals(2, out.get("assigned"));
        assertEquals(List.of("nope", "op1"), out.get("skipped"));
        assertEquals("赵六", out.get("assignee"));
        assertThrows(IllegalArgumentException.class,
                () -> extras.batchAssignVisits("token", Map.of("operIds", List.of())));
    }

    @Test
    void summaryReviewRequiresSavedDraft() {
        when(patientService.findOperation("op1")).thenReturn(
                new Document().append("_id", "op1"));
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_summary_drafts"))).thenReturn(null);
        assertThrows(IllegalArgumentException.class, () -> extras.reviewSummaryDraft(
                "token", "op1", Map.of("result", "approved")));

        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_summary_drafts"))).thenReturn(new Document()
                .append("operId", "op1").append("content", "草稿")
                .append("status", "draft"));
        Map<String, Object> out = extras.reviewSummaryDraft(
                "token", "op1", Map.of("result", "returned", "comment", "补 ASA"));
        assertEquals("returned", out.get("reviewStatus"));
        assertEquals("李四", out.get("reviewedBy"));
        assertThrows(IllegalArgumentException.class, () -> extras.reviewSummaryDraft(
                "token", "op1", Map.of("result", "pass")));
    }

    @Test
    void savedSummaryDraftExposesReviewFields() {
        when(patientService.findOperation("op1")).thenReturn(
                new Document().append("_id", "op1"));
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_summary_drafts"))).thenReturn(new Document()
                .append("operId", "op1").append("content", "草稿")
                .append("status", "draft").append("reviewStatus", "approved")
                .append("reviewedBy", "张三")
                .append("reviewedAt", "2026-12-24T00:00:00Z"));
        Map<String, Object> out = extras.savedSummaryDraft("token", "op1");
        assertEquals("approved", out.get("reviewStatus"));
        assertEquals("张三", out.get("reviewedBy"));
    }
}
