package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 质控整改状态机与咨询留言：mock Mongo，不连真实库。 */
class QualityConsultServiceTest {

    private MongoTemplate app;
    private PatientService patientService;
    private StaffService staffService;
    private MongoCollection<Document> collection;
    private QualityConsultService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        app = mock(MongoTemplate.class);
        patientService = mock(PatientService.class);
        staffService = mock(StaffService.class);
        collection = mock(MongoCollection.class);
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三"));
        when(patientService.requireBinding(anyString())).thenReturn(new Document()
                .append("visitID", "V1").append("name", "王小明"));
        when(app.getCollection(anyString())).thenReturn(collection);
        service = new QualityConsultService(app, patientService, staffService);
    }

    private Map<String, Object> issueBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", "术前核查完成率偏低");
        body.put("metricKey", "preopCheckRate");
        body.put("assignee", "李四");
        body.put("dueDate", "2027-01-10");
        body.put("detail", "近14天低于目标");
        return body;
    }

    @Test
    void createQualityIssueOpen() {
        Map<String, Object> out = service.createQualityIssue("token", issueBody());
        assertEquals("open", out.get("status"));
        assertEquals("张三", out.get("createdBy"));
        assertEquals("2027-01-10", out.get("dueDate"));
        assertNotNull(out.get("id"));
        verify(collection, times(2)).insertOne(any(Document.class));
    }

    @Test
    void createQualityIssueValidation() {
        assertThrows(IllegalArgumentException.class,
                () -> service.createQualityIssue("token", null));
        Map<String, Object> noTitle = issueBody();
        noTitle.remove("title");
        assertThrows(IllegalArgumentException.class,
                () -> service.createQualityIssue("token", noTitle));
        Map<String, Object> badDate = issueBody();
        badDate.put("dueDate", "2027/01/10");
        assertThrows(IllegalArgumentException.class,
                () -> service.createQualityIssue("token", badDate));
        Map<String, Object> longTitle = issueBody();
        longTitle.put("title", "x".repeat(201));
        assertThrows(IllegalArgumentException.class,
                () -> service.createQualityIssue("token", longTitle));
    }

    @Test
    void qualityListValidatesStatus() {
        when(app.find(any(Query.class), eq(Document.class), eq("quality_issues")))
                .thenReturn(List.of());
        when(app.count(any(Query.class), eq("quality_issues"))).thenReturn(3L);
        Map<String, Object> out = service.qualityIssues("token", "open");
        assertEquals(3L, out.get("openCount"));
        assertThrows(IllegalArgumentException.class,
                () -> service.qualityIssues("token", "doing"));
    }

    private Document issue(String status) {
        return new Document().append("id", "q1").append("title", "t")
                .append("assignee", "李四").append("status", status);
    }

    @Test
    void rectifyFromOpenAndRejectClosed() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("quality_issues")))
                .thenReturn(issue("open"));
        Map<String, Object> out = service.rectifyQualityIssue(
                "token", "q1", Map.of("note", "已培训并复查"));
        assertEquals("rectified", out.get("status"));
        assertEquals("张三", out.get("rectifiedBy"));

        when(app.findOne(any(Query.class), eq(Document.class), eq("quality_issues")))
                .thenReturn(issue("closed"));
        assertThrows(IllegalArgumentException.class, () -> service.rectifyQualityIssue(
                "token", "q1", Map.of("note", "x")));
        assertThrows(IllegalArgumentException.class, () -> service.rectifyQualityIssue(
                "token", "q1", Map.of()));
    }

    @Test
    void reviewOnlyFromRectifiedClosedAndReopen() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("quality_issues")))
                .thenReturn(issue("open"));
        assertThrows(IllegalArgumentException.class, () -> service.reviewQualityIssue(
                "token", "q1", Map.of("result", "closed")));

        when(app.findOne(any(Query.class), eq(Document.class), eq("quality_issues")))
                .thenReturn(issue("rectified"));
        Map<String, Object> closed = service.reviewQualityIssue(
                "token", "q1", Map.of("result", "closed", "comment", "达标"));
        assertEquals("closed", closed.get("status"));
        Map<String, Object> reopened = service.reviewQualityIssue(
                "token", "q1", Map.of("result", "reopen"));
        assertEquals("open", reopened.get("status"));
        assertEquals("reopen", reopened.get("reviewStatus"));
        assertThrows(IllegalArgumentException.class, () -> service.reviewQualityIssue(
                "token", "q1", Map.of("result", "pass")));
    }

    @Test
    void qualityIssueNotFound404() {
        when(app.findOne(any(Query.class), eq(Document.class), eq("quality_issues")))
                .thenReturn(null);
        ApiException e = assertThrows(ApiException.class,
                () -> service.rectifyQualityIssue("token", "nope", Map.of("note", "x")));
        assertEquals(404, e.getCode());
    }

    @Test
    void createConsultMessageWithDisclaimerAndMask() {
        Map<String, Object> out = service.createConsultMessage(
                "token", Map.of("content", "术后饮食要注意什么"));
        assertEquals("pending", out.get("status"));
        assertTrue(String.valueOf(out.get("disclaimer")).contains("非急诊"));
        assertFalse(out.containsKey("patientNameMasked"));
        assertThrows(IllegalArgumentException.class,
                () -> service.createConsultMessage("token", Map.of("content", "  ")));
        assertThrows(IllegalArgumentException.class,
                () -> service.createConsultMessage("token",
                        Map.of("content", "x".repeat(1001))));
    }

    @Test
    void createConsultMessageOperOwnership() {
        when(patientService.findOperation("op1")).thenReturn(new Document()
                .append("_id", "op1").append("visitID", "OTHER"));
        ApiException forbidden = assertThrows(ApiException.class,
                () -> service.createConsultMessage(
                        "token", Map.of("content", "问一下", "operId", "op1")));
        assertEquals(403, forbidden.getCode());
        when(patientService.findOperation("op2")).thenReturn(null);
        ApiException notFound = assertThrows(ApiException.class,
                () -> service.createConsultMessage(
                        "token", Map.of("content", "问一下", "operId", "op2")));
        assertEquals(404, notFound.getCode());
    }

    @Test
    void staffConsultListMaskedAndReply() {
        Document msg = new Document().append("id", "c1")
                .append("patientNameMasked", "王**明")
                .append("content", "问题").append("status", "pending")
                .append("createdAt", "2026-12-24T00:00:00Z");
        when(app.find(any(Query.class), eq(Document.class), eq("consult_messages")))
                .thenReturn(List.of(msg));
        when(app.count(any(Query.class), eq("consult_messages"))).thenReturn(1L);
        Map<String, Object> out = service.staffConsultMessages("token", "pending");
        assertEquals(1L, out.get("pendingCount"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) out.get("list");
        assertEquals("王**明", list.get(0).get("patientNameMasked"));
        assertThrows(IllegalArgumentException.class,
                () -> service.staffConsultMessages("token", "doing"));

        when(app.findOne(any(Query.class), eq(Document.class), eq("consult_messages")))
                .thenReturn(msg);
        Map<String, Object> replied = service.replyConsultMessage(
                "token", "c1", Map.of("reply", "请按宣教执行"));
        assertEquals("replied", replied.get("status"));
        assertEquals("张三", replied.get("repliedBy"));
        assertThrows(IllegalArgumentException.class,
                () -> service.replyConsultMessage("token", "c1", Map.of()));
    }

    @Test
    void maskNameRules() {
        assertEquals("—", QualityConsultService.maskName(null));
        assertEquals("王*", QualityConsultService.maskName("王"));
        assertEquals("王*", QualityConsultService.maskName("王明"));
        assertEquals("王**明", QualityConsultService.maskName("王小明"));
    }
}
