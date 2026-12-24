package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.result.UpdateResult;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 交接班（S11）参数校验与确认权限：mock MongoTemplate，不连真实 Mongo。 */
class StaffHandoverServiceTest {

    private MongoTemplate app;
    private StaffService staffService;
    private MongoCollection<Document> collection;
    private StaffHandoverService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        app = mock(MongoTemplate.class);
        staffService = mock(StaffService.class);
        collection = mock(MongoCollection.class);
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三"));
        when(app.getCollection(anyString())).thenReturn(collection);
        service = new StaffHandoverService(app, staffService);
    }

    private Map<String, Object> validBody() {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("title", "3 间术后患者注意镇痛泵");
        item.put("detail", "疼痛评分偏高");
        item.put("priority", "high");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("toStaff", "李四");
        body.put("shiftDate", "2026-12-24");
        body.put("items", List.of(item));
        return body;
    }

    @Test
    void createValidHandoverReturnsPending() {
        Map<String, Object> out = service.create("token", validBody());
        assertEquals("pending", out.get("status"));
        assertNotNull(out.get("id"));
        assertNotNull(out.get("createdAt"));
        // 交接记录 + 审计各写一次
        verify(collection, times(2)).insertOne(any(Document.class));
    }

    @Test
    void createRejectsNullBody() {
        assertThrows(IllegalArgumentException.class, () -> service.create("token", null));
    }

    @Test
    void createRejectsBlankReceiver() {
        Map<String, Object> body = validBody();
        body.put("toStaff", "  ");
        assertThrows(IllegalArgumentException.class, () -> service.create("token", body));
    }

    @Test
    void createRejectsOverlongReceiver() {
        Map<String, Object> body = validBody();
        body.put("toStaff", "名".repeat(51));
        assertThrows(IllegalArgumentException.class, () -> service.create("token", body));
    }

    @Test
    void createRejectsBadShiftDate() {
        Map<String, Object> body = validBody();
        body.put("shiftDate", "2026/12/24");
        assertThrows(IllegalArgumentException.class, () -> service.create("token", body));
    }

    @Test
    void createRejectsEmptyItems() {
        Map<String, Object> body = validBody();
        body.put("items", List.of());
        assertThrows(IllegalArgumentException.class, () -> service.create("token", body));
    }

    @Test
    void createRejectsTooManyItems() {
        Map<String, Object> body = validBody();
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < 51; i++) items.add(Map.of("title", "事项" + i));
        body.put("items", items);
        assertThrows(IllegalArgumentException.class, () -> service.create("token", body));
    }

    @Test
    void createRejectsBlankItemTitle() {
        Map<String, Object> body = validBody();
        body.put("items", List.of(Map.of("title", " ")));
        assertThrows(IllegalArgumentException.class, () -> service.create("token", body));
    }

    @Test
    void createRejectsBadPriority() {
        Map<String, Object> body = validBody();
        body.put("items", List.of(Map.of("title", "事项", "priority", "urgent")));
        assertThrows(IllegalArgumentException.class, () -> service.create("token", body));
    }

    @Test
    void createRejectsOverlongNote() {
        Map<String, Object> body = validBody();
        body.put("note", "注".repeat(1001));
        assertThrows(IllegalArgumentException.class, () -> service.create("token", body));
    }

    @Test
    void listRejectsBadBox() {
        assertThrows(IllegalArgumentException.class, () -> service.list("token", "trash"));
    }

    @Test
    void confirmMissingRecordReturns404() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_handovers")))
                .thenReturn(null);
        ApiException e = assertThrows(ApiException.class,
                () -> service.confirm("token", "no-such-id"));
        assertEquals(404, e.getCode());
    }

    @Test
    void confirmByNonReceiverReturns403() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_handovers")))
                .thenReturn(new Document().append("id", "h1")
                        .append("toStaff", "王五").append("status", "pending"));
        ApiException e = assertThrows(ApiException.class,
                () -> service.confirm("token", "h1"));
        assertEquals(403, e.getCode());
    }

    @Test
    void confirmAlreadyConfirmedIsIdempotent() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_handovers")))
                .thenReturn(new Document().append("id", "h1")
                        .append("toStaff", "张三").append("status", "confirmed")
                        .append("confirmedAt", "2026-12-24T01:00:00Z"));
        Map<String, Object> out = service.confirm("token", "h1");
        assertEquals(Boolean.TRUE, out.get("ok"));
        assertEquals("confirmed", out.get("status"));
        assertEquals("2026-12-24T01:00:00Z", out.get("confirmedAt"));
        verify(collection, never()).updateOne(any(Document.class), any(Document.class));
    }

    @Test
    void confirmPendingSucceeds() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("staff_handovers")))
                .thenReturn(new Document().append("id", "h1")
                        .append("toStaff", "张三").append("status", "pending"));
        UpdateResult result = mock(UpdateResult.class);
        when(result.getModifiedCount()).thenReturn(1L);
        when(collection.updateOne(any(Document.class), any(Document.class))).thenReturn(result);
        Map<String, Object> out = service.confirm("token", "h1");
        assertEquals(Boolean.TRUE, out.get("ok"));
        assertEquals("confirmed", out.get("status"));
        assertNotNull(out.get("confirmedAt"));
    }
}
