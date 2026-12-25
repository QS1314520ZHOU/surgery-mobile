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

/** 业务闭环：术前问卷/康复日记/准备发布校验与归属，mock Mongo 不连真实库。 */
class BusinessLoopServiceTest {

    private MongoTemplate app;
    private PatientService patientService;
    private StaffService staffService;
    private MongoCollection<Document> collection;
    private BusinessLoopService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        app = mock(MongoTemplate.class);
        patientService = mock(PatientService.class);
        staffService = mock(StaffService.class);
        collection = mock(MongoCollection.class);
        when(patientService.requireBinding(anyString()))
                .thenReturn(new Document().append("visitID", "V1"));
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三"));
        when(patientService.findOperation(anyString())).thenReturn(new Document()
                .append("_id", "0123456789abcdef01234567")
                .append("visitID", "V1"));
        when(app.getCollection(anyString())).thenReturn(collection);
        when(app.find(any(Query.class), eq(Document.class), anyString()))
                .thenReturn(List.of());
        service = new BusinessLoopService(app, patientService, staffService);
    }

    private Map<String, Object> questionnaireBody(Map<String, Object> answers) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operId", "0123456789abcdef01234567");
        body.put("answers", answers);
        return body;
    }

    @Test
    void submitQuestionnairePendingReview() {
        Map<String, Object> out = service.submitQuestionnaire("token",
                questionnaireBody(Map.of("allergy", "青霉素", "fasting", "昨晚 22 点后禁食")));
        assertEquals("pending", out.get("reviewStatus"));
        assertNotNull(out.get("submittedAt"));
        verify(collection, times(2)).insertOne(any(Document.class)); // 问卷 + 审计
    }

    @Test
    void submitQuestionnaireRejectsMissingAnswers() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operId", "0123456789abcdef01234567");
        assertThrows(IllegalArgumentException.class,
                () -> service.submitQuestionnaire("token", body));
    }

    @Test
    void submitQuestionnaireRejectsOverlongField() {
        assertThrows(IllegalArgumentException.class, () -> service.submitQuestionnaire("token",
                questionnaireBody(Map.of("allergy", "敏".repeat(501)))));
    }

    @Test
    void submitQuestionnaireRejectsOtherPatientOperation() {
        when(patientService.findOperation(anyString())).thenReturn(new Document()
                .append("_id", "0123456789abcdef01234567")
                .append("visitID", "V2"));
        ApiException e = assertThrows(ApiException.class,
                () -> service.submitQuestionnaire("token",
                        questionnaireBody(Map.of("allergy", "无"))));
        assertEquals(403, e.getCode());
    }

    @Test
    void reviewQuestionnaireRejectsBadStatus() {
        assertThrows(IllegalArgumentException.class, () -> service.reviewQuestionnaire(
                "token", "0123456789abcdef01234567", Map.of("status", "approved")));
    }

    @Test
    void reviewQuestionnaireRequiresSubmission() {
        assertThrows(IllegalArgumentException.class, () -> service.reviewQuestionnaire(
                "token", "0123456789abcdef01234567", Map.of("status", "reviewed")));
    }

    @Test
    void reviewQuestionnaireUpdatesLatest() {
        when(app.find(any(Query.class), eq(Document.class), eq("preop_questionnaires")))
                .thenReturn(List.of(new Document()
                        .append("_id", "q1")
                        .append("operId", "0123456789abcdef01234567")
                        .append("answers", new Document("allergy", "无"))
                        .append("submittedAt", "2026-12-24T00:00:00Z")
                        .append("reviewStatus", "pending")));
        Map<String, Object> out = service.reviewQuestionnaire(
                "token", "0123456789abcdef01234567",
                Map.of("status", "need_more", "comment", "请补充用药"));
        assertEquals("need_more", out.get("reviewStatus"));
        assertEquals("张三", out.get("reviewedBy"));
        verify(collection).updateOne(any(Document.class), any(Document.class));
    }

    @Test
    void myQuestionnaireEmptyWhenNotSubmitted() {
        Map<String, Object> out = service.myQuestionnaire(
                "token", "0123456789abcdef01234567");
        assertEquals(false, out.get("submitted"));
        assertNull(out.get("reviewStatus"));
    }

    @Test
    void rehabDiaryRejectsPainOutOfRange() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operId", "0123456789abcdef01234567");
        body.put("pain", 11);
        assertThrows(IllegalArgumentException.class,
                () -> service.addRehabDiary("token", body));
        body.put("pain", "abc");
        assertThrows(IllegalArgumentException.class,
                () -> service.addRehabDiary("token", body));
    }

    @Test
    void rehabDiaryRejectsEmptyEntry() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operId", "0123456789abcdef01234567");
        assertThrows(IllegalArgumentException.class,
                () -> service.addRehabDiary("token", body));
    }

    @Test
    void rehabDiaryAcceptsValidEntry() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operId", "0123456789abcdef01234567");
        body.put("pain", 3);
        body.put("activity", "下床活动 10 分钟");
        Map<String, Object> out = service.addRehabDiary("token", body);
        assertEquals(true, out.get("ok"));
        verify(collection, times(2)).insertOne(any(Document.class));
    }

    @Test
    void publishPrepValidatesItems() {
        assertThrows(IllegalArgumentException.class, () -> service.publishPrep(
                "token", "0123456789abcdef01234567", Map.of("items", List.of())));
        assertThrows(IllegalArgumentException.class, () -> service.publishPrep(
                "token", "0123456789abcdef01234567",
                Map.of("items", List.of(Map.of("detail", "无标题")))));
        List<Map<String, Object>> many = new java.util.ArrayList<>();
        for (int i = 0; i < 21; i++) many.add(Map.of("title", "事项" + i));
        assertThrows(IllegalArgumentException.class, () -> service.publishPrep(
                "token", "0123456789abcdef01234567", Map.of("items", many)));
    }

    @Test
    void publishPrepIncrementsVersion() {
        when(app.find(any(Query.class), eq(Document.class), eq("prep_publications")))
                .thenReturn(List.of(new Document()
                        .append("operId", "0123456789abcdef01234567")
                        .append("version", 2)
                        .append("publishedAt", "2026-12-24T00:00:00Z")));
        Map<String, Object> out = service.publishPrep(
                "token", "0123456789abcdef01234567",
                Map.of("items", List.of(Map.of("title", "禁食禁饮", "detail", "22 点后"))));
        assertEquals(3, out.get("version"));
        assertEquals(1, out.get("itemCount"));
    }

    @Test
    void prepPublicationEmptyWithAckNull() {
        Map<String, Object> out = service.prepPublication(
                "token", "0123456789abcdef01234567");
        assertEquals(List.of(), out.get("items"));
        assertNull(out.get("patientAckAt"));
    }
}
