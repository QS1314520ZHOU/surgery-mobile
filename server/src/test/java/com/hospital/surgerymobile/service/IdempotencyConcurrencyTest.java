package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.api.GlobalExceptionHandler;
import com.hospital.surgerymobile.config.AppIndexInitializer;
import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.BindRequest;
import com.hospital.surgerymobile.model.LoginRequest;
import com.hospital.surgerymobile.security.LogSanitizer;
import com.mongodb.MongoWriteException;
import com.mongodb.ServerAddress;
import com.mongodb.WriteError;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.result.UpdateResult;
import org.bson.BsonDocument;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 写入幂等 / 并发竞态 / 日志脱敏审计的回归测试：mock Mongo，
 * 用 duplicate key（11000）与 CAS 无匹配模拟并发输家，不连真实库。
 */
class IdempotencyConcurrencyTest {

    private MongoTemplate ordb;
    private MongoTemplate app;
    private MongoCollection<Document> collection;
    private PatientService patientService;
    private StaffService staffService;
    private ProgressService progress;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ordb = mock(MongoTemplate.class);
        app = mock(MongoTemplate.class);
        collection = mock(MongoCollection.class);
        patientService = mock(PatientService.class);
        staffService = mock(StaffService.class);
        progress = mock(ProgressService.class);
        when(app.getCollection(anyString())).thenReturn(collection);
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三"));
        when(patientService.requireBinding(anyString())).thenReturn(new Document()
                .append("visitID", "V1").append("name", "王小明"));
    }

    private static MongoWriteException duplicateKey() {
        return new MongoWriteException(
                new WriteError(11000, "E11000 duplicate key", new BsonDocument()),
                new ServerAddress());
    }

    private static UpdateResult result(long matched, long modified) {
        UpdateResult r = mock(UpdateResult.class);
        when(r.getMatchedCount()).thenReturn(matched);
        when(r.getModifiedCount()).thenReturn(modified);
        when(r.getUpsertedId()).thenReturn(null);
        return r;
    }

    // ---------- 日志脱敏 ----------

    @Test
    void sanitizerMasksSecretsTokensPhoneAndIdCard() {
        String raw = "url=https://api.weixin.qq.com/x?access_token=TOK123&secret=SEC456"
                + " password=hunter2 \"token\":\"abc-def\" Bearer xyz.token"
                + " phone=13812345678 id=110101199001011234"
                + " mongodb://user:p4ss@127.0.0.1:27017/db"
                + " errcode=40001 operId=0123456789abcdef01234567";
        String out = LogSanitizer.sanitize(raw);
        assertFalse(out.contains("TOK123"), out);
        assertFalse(out.contains("SEC456"), out);
        assertFalse(out.contains("hunter2"), out);
        assertFalse(out.contains("abc-def"), out);
        assertFalse(out.contains("xyz.token"), out);
        assertFalse(out.contains("13812345678"), out);
        assertFalse(out.contains("110101199001011234"), out);
        assertFalse(out.contains("p4ss"), out);
        // 业务标识与错误码保留，便于排查
        assertTrue(out.contains("errcode=40001"), out);
        assertTrue(out.contains("0123456789abcdef01234567"), out);
        assertNull(LogSanitizer.sanitize(null));
    }

    @Test
    void requestToStringDoesNotLeakCredentials() {
        LoginRequest login = new LoginRequest();
        login.setLoginName("s1");
        login.setPassword("hunter2");
        login.setBindTicket("ticket-abc");
        assertFalse(login.toString().contains("hunter2"));
        assertFalse(login.toString().contains("ticket-abc"));

        BindRequest bind = new BindRequest();
        bind.setVisitID("V1");
        bind.setName("王小明");
        bind.setIdCardLast4("1234");
        bind.setSmsCode("654321");
        bind.setBindTicket("ticket-abc");
        assertFalse(bind.toString().contains("1234"));
        assertFalse(bind.toString().contains("654321"));
        assertFalse(bind.toString().contains("ticket-abc"));
    }

    @Test
    void globalHandlerSanitizesBusinessMessageAndHidesInternal() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        var api = handler.handleApi(
                new ApiException(502, "上游失败 secret=SEC456 token=TOK123"));
        assertEquals(502, api.getBody().getCode());
        assertFalse(api.getBody().getMessage().contains("SEC456"));
        assertFalse(api.getBody().getMessage().contains("TOK123"));

        var unexpected = handler.handleUnexpected(new RuntimeException(
                "E11000 dup key { token: \"TOK123\", phone: \"13812345678\" }"));
        assertEquals(500, unexpected.getStatusCodeValue());
        assertEquals("服务器内部错误，请稍后重试",
                unexpected.getBody().getMessage());
    }

    // ---------- MongoWrites 基础 ----------

    @Test
    void deterministicIdStablePerScopeOwnerKey() {
        String a = MongoWrites.deterministicId("quality_issue", "s1", "k1");
        assertEquals(a, MongoWrites.deterministicId("quality_issue", "s1", "k1"));
        assertNotEquals(a, MongoWrites.deterministicId("quality_issue", "s2", "k1"));
        assertNotEquals(a, MongoWrites.deterministicId("consult_message", "s1", "k1"));
        assertEquals("k1", MongoWrites.idempotencyKey(Map.of("idempotencyKey", "k1")));
        assertEquals("k2", MongoWrites.idempotencyKey(Map.of("clientRequestId", "k2")));
        assertNull(MongoWrites.idempotencyKey(Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> MongoWrites.idempotencyKey(Map.of("idempotencyKey", "bad key!")));
    }

    @Test
    void upsertRetriesAfterDuplicateKey() {
        Document filter = new Document("taskId", "t1");
        Document update = new Document("$set", new Document("status", "processed"));
        when(collection.updateOne(any(Document.class), any(Document.class), any()))
                .thenThrow(duplicateKey());
        UpdateResult retried = result(1, 1);
        when(collection.updateOne(any(Document.class), any(Document.class)))
                .thenReturn(retried);
        UpdateResult r = MongoWrites.upsert(collection, filter, update);
        assertEquals(1, r.getMatchedCount());
        verify(collection).updateOne(any(Document.class), any(Document.class));
    }

    @Test
    void uniqueIndexesCoverNaturalKeys() {
        var indexes = AppIndexInitializer.indexes();
        assertTrue(indexes.stream().anyMatch(i -> i.collection.equals("bindings")
                && i.keys.containsKey("visitID")));
        assertTrue(indexes.stream().anyMatch(i -> i.collection.equals("staff_sessions")
                && i.keys.containsKey("staffId")));
        assertTrue(indexes.stream().anyMatch(i -> i.collection.equals("prep_publications")
                && i.keys.containsKey("operId") && i.keys.containsKey("version")));
        assertTrue(indexes.stream().anyMatch(i -> i.collection.equals("staff_task_processes")
                && i.keys.containsKey("taskId")));
        // 随访幂等键为 partial 唯一（无键记录可多条）
        assertTrue(indexes.stream().anyMatch(i -> i.collection.equals("patient_surveys")
                && i.partial != null));
    }

    // ---------- 创建类幂等 ----------

    @Test
    void questionnaireDuplicateKeyReturnsExistingWithoutAudit() {
        BusinessLoopService loop = new BusinessLoopService(app, patientService, staffService);
        Document op = new Document().append("_id", "op1").append("visitID", "V1");
        when(patientService.findOperation("op1")).thenReturn(op);
        doThrow(duplicateKey()).when(collection).insertOne(any(Document.class));
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("preop_questionnaires"))).thenReturn(new Document()
                .append("submittedAt", "2026-12-24T00:00:00Z")
                .append("reviewStatus", "pending"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operId", "op1");
        body.put("answers", Map.of("allergy", "无"));
        body.put("idempotencyKey", "q-1");
        Map<String, Object> out = loop.submitQuestionnaire("token", body);
        assertEquals(true, out.get("duplicated"));
        assertEquals("2026-12-24T00:00:00Z", out.get("submittedAt"));
        // 只有失败的那次插入尝试，没有审计插入
        verify(collection, times(1)).insertOne(any(Document.class));
    }

    @Test
    void publishPrepVersionConflictRetriesWithNextVersion() {
        BusinessLoopService loop = new BusinessLoopService(app, patientService, staffService);
        Document op = new Document().append("_id", "op1").append("visitID", "V1");
        when(patientService.findOperation("op1")).thenReturn(op);
        when(app.find(any(Query.class), eq(Document.class), eq("prep_publications")))
                .thenReturn(List.of(new Document().append("version", 1)))
                .thenReturn(List.of(new Document().append("version", 2)));
        // 第一次发布撞 (operId,version) 唯一索引，第二次成功，第三次为审计
        doThrow(duplicateKey()).doReturn(null).doReturn(null)
                .when(collection).insertOne(any(Document.class));
        Map<String, Object> out = loop.publishPrep("token", "op1",
                Map.of("items", List.of(Map.of("title", "禁食"))));
        assertEquals(3, out.get("version"));
        assertEquals(false, out.get("duplicated"));
    }

    @Test
    void surveyConcurrentDuplicateReturnsExisting() {
        PatientExtrasService extras = new PatientExtrasService(
                ordb, app, patientService, progress,
                mock(PatientFlowService.class));
        Document op = new Document().append("_id", "op1").append("visitID", "V1");
        when(patientService.findOperation("op1")).thenReturn(op);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("patient_surveys")))
                .thenReturn(null)
                .thenReturn(new Document().append("_id", "survey-1"));
        doThrow(duplicateKey()).when(collection).insertOne(any(Document.class));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operId", "op1");
        body.put("painScore", 3);
        body.put("idempotencyKey", "sv-1");
        Map<String, Object> out = extras.submitSurvey("token", body);
        assertEquals(true, out.get("duplicated"));
        assertEquals("survey-1", out.get("id"));
    }

    // ---------- 状态机 CAS / 重试幂等 ----------

    @Test
    void qualityReviewRetryIsIdempotent() {
        QualityConsultService svc = new QualityConsultService(app, patientService, staffService);
        when(app.findOne(any(Query.class), eq(Document.class), eq("quality_issues")))
                .thenReturn(new Document().append("id", "q1")
                        .append("status", "closed")
                        .append("reviewStatus", "closed")
                        .append("reviewedBy", "张三")
                        .append("reviewedAt", "2026-12-24T00:00:00Z"));
        Map<String, Object> out = svc.reviewQualityIssue("token", "q1",
                Map.of("result", "closed"));
        assertEquals(true, out.get("duplicated"));
        assertEquals("closed", out.get("status"));
        verify(collection, never()).updateOne(any(Document.class), any(Document.class));
        verify(collection, never()).insertOne(any(Document.class));
    }

    @Test
    void qualityRectifyCasConflictRejected() {
        QualityConsultService svc = new QualityConsultService(app, patientService, staffService);
        when(app.findOne(any(Query.class), eq(Document.class), eq("quality_issues")))
                .thenReturn(new Document().append("id", "q1")
                        .append("status", "open").append("rectifiedAt", null));
        UpdateResult none = result(0, 0);
        when(collection.updateOne(any(Document.class), any(Document.class)))
                .thenReturn(none);
        assertThrows(IllegalArgumentException.class, () ->
                svc.rectifyQualityIssue("token", "q1", Map.of("note", "已整改")));
        verify(collection, never()).insertOne(any(Document.class));
    }

    @Test
    void consultReplyDuplicateDoesNotReauditOrRenotify() {
        QualityConsultService svc = new QualityConsultService(app, patientService, staffService);
        when(app.findOne(any(Query.class), eq(Document.class), eq("consult_messages")))
                .thenReturn(new Document().append("id", "c1")
                        .append("status", "replied")
                        .append("reply", "请按医嘱")
                        .append("repliedBy", "张三")
                        .append("repliedAt", "2026-12-24T00:00:00Z")
                        .append("visitID", "V1"));
        Map<String, Object> out = svc.replyConsultMessage("token", "c1",
                Map.of("reply", "请按医嘱"));
        assertEquals(true, out.get("duplicated"));
        verify(collection, never()).updateOne(any(Document.class), any(Document.class));
        verify(collection, never()).insertOne(any(Document.class));
    }

    @Test
    void taskClaimByOtherRejectedAndMineIdempotent() {
        StaffExtrasService extras = new StaffExtrasService(
                ordb, app, progress, staffService, patientService);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_task_processes"))).thenReturn(new Document()
                .append("taskId", "staff-check-op1").append("status", "processing")
                .append("claimedBy", "李四").append("staffId", "s2")
                .append("claimedAt", "2026-12-24T00:00:00Z"));
        assertThrows(IllegalArgumentException.class,
                () -> extras.claimNotification("token", "staff-check-op1"));

        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_task_processes"))).thenReturn(new Document()
                .append("taskId", "staff-check-op1").append("status", "processing")
                .append("claimedBy", "张三").append("staffId", "s1")
                .append("claimedAt", "2026-12-24T00:00:00Z"));
        Map<String, Object> out = extras.claimNotification("token", "staff-check-op1");
        assertEquals("processing", out.get("status"));
        assertEquals("2026-12-24T00:00:00Z", out.get("claimedAt"));
        verify(collection, never()).updateOne(
                any(Document.class), any(Document.class), any());
    }

    @Test
    void taskProcessConcurrentLoserReturnsWinner() {
        StaffExtrasService extras = new StaffExtrasService(
                ordb, app, progress, staffService, patientService);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_task_processes")))
                .thenReturn(new Document().append("taskId", "staff-check-op1")
                        .append("status", "processing"))
                .thenReturn(new Document().append("taskId", "staff-check-op1")
                        .append("status", "processed")
                        .append("processedBy", "李四")
                        .append("processedAt", "2026-12-24T01:00:00Z"));
        UpdateResult none = result(0, 0);
        when(collection.updateOne(any(Document.class), any(Document.class), any()))
                .thenReturn(none);
        Map<String, Object> out = extras.processNotification("token", "staff-check-op1", null);
        assertEquals("processed", out.get("status"));
        assertEquals("李四", out.get("processedBy"));
        // 输家不写审计
        verify(collection, never()).insertOne(any(Document.class));
    }

    @Test
    void handoverConfirmItemUsesPositionalCasUpdate() {
        StaffHandoverService svc = new StaffHandoverService(app, staffService);
        Document doc = new Document().append("id", "h1")
                .append("toStaff", "张三").append("status", "pending")
                .append("items", List.of(
                        new Document().append("title", "事项一")
                                .append("confirmedBy", null)
                                .append("confirmedAt", null),
                        new Document().append("title", "事项二")
                                .append("confirmedBy", null)
                                .append("confirmedAt", null)));
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_handovers"))).thenReturn(doc);
        UpdateResult retried = result(1, 1);
        when(collection.updateOne(any(Document.class), any(Document.class)))
                .thenReturn(retried);
        Map<String, Object> out = svc.confirmItem("token", "h1", 0);
        assertEquals(1L, out.get("confirmedItemCount"));
        assertEquals("pending", out.get("status"));
        ArgumentCaptor<Document> filter = ArgumentCaptor.forClass(Document.class);
        verify(collection).updateOne(filter.capture(), any(Document.class));
        assertTrue(filter.getValue().containsKey("items.0.confirmedAt"),
                String.valueOf(filter.getValue()));
        // 审计只写一次
        verify(collection, times(1)).insertOne(any(Document.class));
    }

    @Test
    void messageAckConcurrentLoserDoesNotAudit() {
        PatientFlowService flow = new PatientFlowService(
                ordb, app, progress, patientService);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("patient_message_acks")))
                .thenReturn(null)
                .thenReturn(new Document()
                        .append("ackedAt", "2026-12-24T08:00:00Z"));
        // upsert 命中赢家记录（matched=1, 无 upsertedId）
        UpdateResult matched = result(1, 0);
        when(collection.updateOne(any(Document.class), any(Document.class), any()))
                .thenReturn(matched);
        Map<String, Object> out = flow.ackMessage("token", "op1-schedule-1");
        assertEquals("2026-12-24T08:00:00Z", out.get("ackedAt"));
        verify(collection, never()).insertOne(any(Document.class));
    }

    @Test
    void familyRevokeCasLoserDoesNotAudit() {
        PatientExtrasService extras = new PatientExtrasService(
                ordb, app, patientService, progress,
                mock(PatientFlowService.class));
        when(app.findOne(any(Query.class), eq(Document.class), eq("family_shares")))
                .thenReturn(new Document().append("shareToken", "share-1")
                        .append("visitID", "V1").append("operId", "op1")
                        .append("scope", "progress").append("revokedAt", null));
        UpdateResult none = result(0, 0);
        when(collection.updateOne(any(Document.class), any(Document.class)))
                .thenReturn(none);
        Map<String, Object> out = extras.revokeFamilyShare("token", "share-1");
        assertEquals("revoked", out.get("status"));
        verify(collection, never()).insertOne(any(Document.class));
    }

    @Test
    void wechatTicketClaimLoserCannotBind() {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        Map<String, WechatService.AppConfig> configs = new LinkedHashMap<>();
        configs.put("patient", new WechatService.AppConfig(true, "appid", "secret",
                "", Map.of()));
        configs.put("staff", new WechatService.AppConfig(false, "", "", "", Map.of()));
        WechatService svc = new WechatService(app,
                new WechatServiceTest.FakeHttp(), patientService, staffService,
                configs, clock::get);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("wechat_bind_tickets"))).thenReturn(new Document()
                .append("_id", "hash").append("app", "patient")
                .append("openid", "openid-1").append("used", false)
                .append("expiresAtMillis", clock.get() + 60_000));
        // 票据已被并发核销
        UpdateResult none = result(0, 0);
        when(collection.updateOne(any(Document.class), any(Document.class)))
                .thenReturn(none);
        assertThrows(IllegalArgumentException.class,
                () -> svc.completeBind("ticket", "patient", "V1"));
        verify(collection, never()).insertOne(any(Document.class));
        verify(collection, never()).deleteMany(any(Document.class));
    }
}
