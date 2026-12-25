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
                        .append("trueName", "张三")
                        .append("createdAt", java.time.Instant.now().toString()));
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
        // 无周期手术时取消口径为 0、分布为空，不画假率
        assertEquals(0L, out.get("cancelTotal"));
        assertEquals(List.of(), out.get("cancelReasons"));
        assertNotNull(out.get("cancelReasonNote"));
    }

    private Document zk(String operId, String code, String text) {
        return new Document("operId", operId)
                .append("zkItemcode", code).append("text", text);
    }

    @Test
    void classifyCancelReasonPrefersTextByCodePriority() {
        // 入室后麻醉取消优先级高于取消手术；text 非空用 text
        assertEquals("患者病情变化", StaffService.classifyCancelReason(List.of(
                zk("op1", "取消手术", "旧码原因"),
                zk("op1", "入室后麻醉取消", " 患者病情变化 "))));
        assertEquals("麻醉开始后手术取消（原因未填写）",
                StaffService.classifyCancelReason(List.of(
                        zk("op1", "麻醉开始后手术取消", "  "))));
        assertEquals("入室后麻醉取消（原因未填写）",
                StaffService.classifyCancelReason(List.of(
                        zk("op1", "入室后麻醉取消", null))));
    }

    @Test
    void classifyCancelReasonWithoutRecordIsUnrecorded() {
        assertEquals("原因未记录", StaffService.classifyCancelReason(List.of()));
        assertEquals("原因未记录", StaffService.classifyCancelReason(null));
        assertEquals("原因未记录", StaffService.classifyCancelReason(
                List.of(zk("op1", "其他质控项", "无关"))));
    }

    @Test
    void cancelReasonDistributionSumsToCancelTotal() {
        List<Map<String, Object>> rows = StaffService.cancelReasonDistribution(
                List.of("op1", "op2", "op3", "op3"),
                List.of(zk("op1", "入室后麻醉取消", ""),
                        zk("op2", "麻醉开始后手术取消", "术中发现禁忌")),
                4);
        long sum = rows.stream()
                .mapToLong(r -> ((Number) r.get("count")).longValue()).sum();
        assertEquals(4L, sum, "分布合计必须等于已取消总数（含无 operId 差额）");
        Map<String, Map<String, Object>> byReason = new java.util.HashMap<>();
        rows.forEach(r -> byReason.put(String.valueOf(r.get("reason")), r));
        assertEquals(1L, byReason.get("入室后麻醉取消（原因未填写）").get("count"));
        assertEquals(25.0,
                (Double) byReason.get("术中发现禁忌").get("rate"), 0.001);
        // op3 无质控记录 1 台 + 无 operId 差额 1 台
        assertEquals(2L, byReason.get("原因未记录").get("count"));
        assertEquals(50.0, (Double) byReason.get("原因未记录").get("rate"), 0.001);
        assertEquals("原因未记录", rows.get(0).get("reason"), "按 count 降序");
    }

    @Test
    void cancelReasonDistributionZeroTotalIsEmpty() {
        assertEquals(List.of(),
                StaffService.cancelReasonDistribution(List.of(), List.of(), 0));
    }
}
