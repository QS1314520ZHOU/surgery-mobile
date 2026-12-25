package com.hospital.surgerymobile.service;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 时间字段时区口径回归：机器字段 ISO UTC 直出、展示文本按上海时区。
 * 截图案例：计划 2026-11-26 15:00（上海）→ 禁食截止 ISO 为
 * 2026-11-25T23:00:00Z，本地时刻是 11-26 07:00，实际时刻无偏移。
 */
class TimeFormatTest {

    @Test
    void displayTimeConvertsUtcIsoToShanghai() {
        assertEquals("2026-11-26 07:00",
                ProgressService.displayTime("2026-11-25T23:00:00Z"));
        assertEquals("2026-11-26 15:00",
                ProgressService.displayTime(Instant.parse("2026-11-26T07:00:00Z")));
        assertEquals("2026-11-26 15:00", ProgressService.displayTime(
                Date.from(Instant.parse("2026-11-26T07:00:00Z"))));
    }

    @Test
    void displayTimeTreatsNaiveStringAsShanghaiLocal() {
        assertEquals("2026-11-26 15:00",
                ProgressService.displayTime("2026-11-26 15:00:00"));
        assertEquals("2026-11-26 15:00",
                ProgressService.displayTime("2026-11-26T15:00:00"));
    }

    @Test
    void displayTimeNullAndUnparseable() {
        assertNull(ProgressService.displayTime(null));
        assertNull(ProgressService.displayTime("  "));
        assertEquals("待定", ProgressService.displayTime("待定"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> fastingFor(Object planTime) {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        ProgressService progress = mock(ProgressService.class);
        PatientService patientService = mock(PatientService.class);
        when(patientService.requireBinding(anyString()))
                .thenReturn(new Document().append("visitID", "V1"));
        Document op = new Document()
                .append("_id", "op1")
                .append("visitID", "V1")
                .append("schedule", new Document()
                        .append("planTime", planTime)
                        .append("operRoom", "3"))
                .append("appliedInfo", new Document()
                        .append("nishiOper", "测试手术"));
        when(patientService.findOperation(anyString())).thenReturn(op);
        when(patientService.profile(any())).thenReturn(Map.of());
        Map<String, Object> timeline = new LinkedHashMap<>();
        timeline.put("operId", "op1");
        timeline.put("phase", "scheduled");
        timeline.put("phaseLabel", "已排班");
        when(progress.buildTimeline(any())).thenReturn(timeline);
        when(app.find(any(Query.class), eq(Document.class), anyString()))
                .thenReturn(List.of());
        PatientFlowService service =
                new PatientFlowService(ordb, app, progress, patientService);
        return (Map<String, Object>) service.prep("token", "op1").get("fasting");
    }

    @Test
    void fastingCutoffInstantIsPlanMinusEightAndTwoHours() {
        // ORDB BSON Date：2026-11-26T07:00:00Z = 上海 11-26 15:00
        Map<String, Object> fasting = fastingFor(
                Date.from(Instant.parse("2026-11-26T07:00:00Z")));
        assertEquals("2026-11-26T07:00:00Z", fasting.get("planTime"));
        assertEquals("2026-11-25T23:00:00Z", fasting.get("noFoodBy"));
        assertEquals("2026-11-26T05:00:00Z", fasting.get("noWaterBy"));
        // 本地展示时刻：禁食 11-26 07:00、禁饮 11-26 13:00，无 8 小时偏移
        assertEquals("2026-11-26 07:00",
                ProgressService.displayTime(fasting.get("noFoodBy")));
        assertEquals("2026-11-26 13:00",
                ProgressService.displayTime(fasting.get("noWaterBy")));
    }

    @Test
    void fastingCutoffFromNaiveLocalStringMatchesDate() {
        // 若 ORDB 存无时区本地字符串，按上海时区解释，结果与 BSON Date 一致
        Map<String, Object> fasting = fastingFor("2026-11-26 15:00:00");
        assertEquals("2026-11-25T23:00:00Z", fasting.get("noFoodBy"));
        assertEquals("2026-11-26T05:00:00Z", fasting.get("noWaterBy"));
    }
}
