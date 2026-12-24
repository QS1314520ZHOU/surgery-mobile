package com.hospital.surgerymobile.service;

import com.mongodb.client.AggregateIterable;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 质控（S09）口径：分母为零不画假率。mock MongoTemplate，不连真实 Mongo。 */
class StaffServiceStatsTest {

    private MongoTemplate ordb;
    private MongoTemplate app;
    private ProgressService progress;
    private StaffService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ordb = mock(MongoTemplate.class);
        app = mock(MongoTemplate.class);
        progress = mock(ProgressService.class);
        PatientService patientService = mock(PatientService.class);
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_sessions")))
                .thenReturn(new Document().append("staffId", "s1")
                        .append("trueName", "张三"));
        when(ordb.find(any(Query.class), eq(Document.class), anyString()))
                .thenReturn(List.of());
        MongoCollection<Document> collection = mock(MongoCollection.class);
        AggregateIterable<Document> aggregate = mock(AggregateIterable.class);
        when(ordb.getCollection(anyString())).thenReturn(collection);
        when(collection.aggregate(anyList())).thenReturn(aggregate);
        when(aggregate.into(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(progress.dailyVolume(anyInt())).thenReturn(List.of());
        service = new StaffService(ordb, app, progress, patientService, "");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> metrics(Map<String, Object> out) {
        return (List<Map<String, Object>>) out.get("metrics");
    }

    @Test
    void statsRejectsUnsupportedDays() {
        assertThrows(IllegalArgumentException.class, () -> service.stats("token", 15));
    }

    @Test
    void statsZeroDenominatorRatesAreNull() {
        when(ordb.count(any(Query.class), anyString())).thenReturn(0L);
        Map<String, Object> out = service.stats("token", 7);
        List<Map<String, Object>> metrics = metrics(out);
        assertEquals(7, metrics.size());
        for (Map<String, Object> metric : metrics) {
            assertEquals(0L, metric.get("denominator"), String.valueOf(metric.get("key")));
            assertNull(metric.get("rate"),
                    metric.get("key") + " 分母为 0 时 rate 必须为 null，不画假完成率");
            assertNotNull(metric.get("definition"));
        }
        assertEquals(0, out.get("periodOperationTotal") instanceof Number
                ? ((Number) out.get("periodOperationTotal")).intValue() : -1);
    }

    @Test
    void statsDailyVolumeZeroFilledForPeriod() {
        when(ordb.count(any(Query.class), anyString())).thenReturn(0L);
        Map<String, Object> out = service.stats("token", 7);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> daily = (List<Map<String, Object>>) out.get("dailyVolume");
        assertEquals(7, daily.size());
        for (Map<String, Object> row : daily) {
            assertEquals(0, row.get("count"));
            assertNotNull(row.get("date"));
        }
    }

    @Test
    void statsLegacyRatesComputedAsPercent() {
        // operation 集合依次被 count：手术总数 10、急诊 2、今日排班 3
        when(ordb.count(any(Query.class), eq("operation"))).thenReturn(10L, 2L, 3L);
        when(ordb.count(any(Query.class), eq("mazuiDan"))).thenReturn(8L);
        when(ordb.count(any(Query.class), eq("zhiKongItemData"))).thenReturn(0L);
        Map<String, Object> out = service.stats("token", 14);
        assertEquals(20.0, (Double) out.get("urgentRate"), 0.001);
        assertEquals(80.0, (Double) out.get("documentRate"), 0.001);
        assertEquals(10L, out.get("urgentRateDenominator"));
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) out.get("meta");
        assertEquals(14, meta.get("days"));
        assertEquals("Asia/Shanghai", meta.get("timezone"));
    }
}
