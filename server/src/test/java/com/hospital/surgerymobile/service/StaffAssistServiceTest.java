package com.hospital.surgerymobile.service;

import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** A03/A04/A05/S11 纯函数与口径测试，不连 Mongo。 */
class StaffAssistServiceTest {

    @Test
    void workSummarySectionsAndCounts() {
        List<Map<String, Object>> list = List.of(
                Map.of("source", "急诊", "status", "pending", "priority", "high",
                        "overdue", true),
                Map.of("source", "咨询留言", "status", "pending"),
                Map.of("source", "术后访视", "status", "processed"),
                Map.of("source", "交接班", "status", "pending"));
        Map<String, Object> out = StaffAssistService.summarize(list,
                LocalDate.of(2026, 12, 24));
        assertEquals("template", out.get("mode"));
        assertEquals(3L, out.get("pendingCount"));
        assertEquals(1L, out.get("overdueCount"));
        assertTrue(String.valueOf(out.get("summary")).contains("非")
                || String.valueOf(out.get("note")).contains("非模型"));
        assertEquals(4, ((List<?>) out.get("sections")).size());
    }

    @Test
    void workSummaryEmpty() {
        Map<String, Object> out = StaffAssistService.summarize(List.of(),
                LocalDate.of(2026, 12, 24));
        assertEquals(0L, out.get("pendingCount"));
        assertTrue(String.valueOf(out.get("summary")).contains("0 项"));
    }

    @Test
    void statsQueryParseRecognized() {
        Map<String, Object> p = StaffAssistService.parseQuestion("近7天急诊占比是多少");
        assertEquals(Boolean.TRUE, p.get("recognized"));
        assertEquals("urgentRate", p.get("metricKey"));
        assertEquals(7, p.get("days"));
        Map<String, Object> d = StaffAssistService.parseQuestion("近一个月骨科科室手术量");
        assertEquals("deptVolume", d.get("metricKey"));
        assertEquals(30, d.get("days"));
        assertEquals("骨科", d.get("dept"));
    }

    @Test
    void statsQueryParseUnknownReturnsOptions() {
        Map<String, Object> p = StaffAssistService.parseQuestion("帮我删掉所有数据");
        assertEquals(Boolean.FALSE, p.get("recognized"));
        assertFalse(((List<?>) p.get("options")).isEmpty());
    }

    @Test
    void workloadOccupancySamplesAndPersonUnavailable() {
        Document op1 = op("1间", "2026-12-24T08:00:00Z", "2026-12-24T10:00:00Z");
        Document op2 = op("1间", "2026-12-24T11:00:00Z", "2026-12-24T12:00:00Z");
        Document op3 = op("2间", null, null);
        Map<String, Object> w = StaffService.workload(List.of(op1, op2, op3),
                Map.of("骨科", 3L));
        @SuppressWarnings("unchecked")
        Map<String, Object> occ = (Map<String, Object>) w.get("occupancy");
        assertEquals(Boolean.TRUE, occ.get("available"));
        assertEquals(2, occ.get("samples"));
        assertEquals(1L, occ.get("excluded"));
        assertEquals(90.0, occ.get("avgMinutes"));
        @SuppressWarnings("unchecked")
        Map<String, Object> person = (Map<String, Object>) w.get("byPerson");
        assertEquals(Boolean.FALSE, person.get("available"));
        assertEquals(1, ((List<?>) w.get("byDept")).size());
        assertEquals(2, ((List<?>) w.get("byRoom")).size());
    }

    @Test
    void workloadOccupancyInsufficientNotShown() {
        Map<String, Object> w = StaffService.workload(
                List.of(op("1间", "2026-12-24T08:00:00Z", "2026-12-24T09:00:00Z")),
                Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> occ = (Map<String, Object>) w.get("occupancy");
        assertEquals(Boolean.FALSE, occ.get("available"));
        assertNull(occ.get("avgMinutes"));
    }

    @Test
    void completenessLocatorAndUnknownDistinction() {
        List<Map<String, Object>> items = StaffExtrasService.completenessItems(
                new Date(), "1间", "诊断", "全麻",
                "0123456789abcdef01234567", Map.of(), 6, true, "reviewed");
        Map<String, Object> asa = items.stream()
                .filter(i -> "asa".equals(i.get("key"))).findFirst().orElseThrow();
        assertEquals("unknown", asa.get("status"));
        assertEquals("unknown", asa.get("applicability"));
        assertEquals("documents/anesthesia", asa.get("locator"));
        assertNotNull(asa.get("source"));
        Map<String, Object> out = StaffExtrasService.completenessOut("x", items);
        assertTrue(((List<?>) out.get("unknownItems")).contains("ASA"));
        assertTrue(((List<?>) out.get("missingItems")).contains("四类文书"));
        assertTrue(((List<?>) out.get("notApplicableItems")).isEmpty());
    }

    private static Document op(String room, String in, String out) {
        Document status = new Document();
        if (in != null) status.append("inRoomTime", Date.from(java.time.Instant.parse(in)));
        if (out != null) status.append("outRoomTime", Date.from(java.time.Instant.parse(out)));
        return new Document()
                .append("schedule", new Document().append("operRoom", room)
                        .append("flag", "已安排"))
                .append("status", status);
    }
}
