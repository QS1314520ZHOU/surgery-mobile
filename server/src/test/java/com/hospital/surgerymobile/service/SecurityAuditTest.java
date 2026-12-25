package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.api.AppHelpController;
import com.hospital.surgerymobile.config.MongoConfig;
import com.hospital.surgerymobile.config.ReadOnlyMongoTemplate;
import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.BindRequest;
import com.hospital.surgerymobile.security.LoginThrottle;
import com.hospital.surgerymobile.security.SessionExpiry;
import com.hospital.surgerymobile.security.StaffIdentity;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 安全审计修复回归：ORDB 只读强制、患者归属（visitID+patientID）、
 * 会话过期、登录节流、自审禁止、待办认领排他与 id 白名单、
 * 交接接收人工号优先、app-help 鉴权、绑定身份证证明。
 * 全部 mock，不连真实库。
 */
class SecurityAuditTest {

    // ---------- ORDB 只读 ----------

    @Test
    @SuppressWarnings("unchecked")
    void readOnlyTemplateBlocksWritesButAllowsReads() {
        MongoClient client = mock(MongoClient.class);
        MongoDatabase db = mock(MongoDatabase.class);
        MongoCollection<Document> coll = mock(MongoCollection.class);
        when(client.getDatabase("ORDB")).thenReturn(db);
        when(db.getCollection("operation")).thenReturn(coll);
        when(db.getCollection("operation", Document.class)).thenReturn(coll);
        ReadOnlyMongoTemplate ordb = new ReadOnlyMongoTemplate(client, "ORDB");

        // 模板层写方法
        assertThrows(UnsupportedOperationException.class,
                () -> ordb.save(new Document()));
        assertThrows(UnsupportedOperationException.class,
                () -> ordb.insert(new Document(), "operation"));
        assertThrows(UnsupportedOperationException.class,
                () -> ordb.updateFirst(new Query(),
                        new Update().set("x", 1), "operation"));
        assertThrows(UnsupportedOperationException.class,
                () -> ordb.remove(new Query(), "operation"));
        assertThrows(UnsupportedOperationException.class,
                () -> ordb.dropCollection("operation"));

        // 集合代理写方法
        MongoCollection<Document> proxy = ordb.getCollection("operation");
        assertThrows(UnsupportedOperationException.class,
                () -> proxy.insertOne(new Document()));
        assertThrows(UnsupportedOperationException.class,
                () -> proxy.updateOne(new Document(), new Document()));
        assertThrows(UnsupportedOperationException.class,
                () -> proxy.deleteMany(new Document()));
        assertThrows(UnsupportedOperationException.class,
                () -> proxy.findOneAndUpdate(new Document(), new Document()));
        assertThrows(UnsupportedOperationException.class, proxy::drop);
        // aggregate $out/$merge 写回拦截，普通聚合放行到驱动层
        assertThrows(UnsupportedOperationException.class,
                () -> proxy.aggregate(List.of(
                        new Document("$out", "evil"))));
        assertThrows(UnsupportedOperationException.class,
                () -> proxy.aggregate(List.of(
                        new Document("$merge", "evil"))));
        proxy.aggregate(List.of(new Document("$match", new Document())));
        verify(coll).aggregate(anyList());

        // 数据库代理：建集合/删库/runCommand 拦截，getCollection 仍只读
        MongoDatabase dbProxy = ordb.getDb();
        assertThrows(UnsupportedOperationException.class,
                () -> dbProxy.createCollection("evil"));
        assertThrows(UnsupportedOperationException.class, dbProxy::drop);
        assertThrows(UnsupportedOperationException.class,
                () -> dbProxy.runCommand(new Document("drop", "operation")));
        assertThrows(UnsupportedOperationException.class,
                () -> dbProxy.getCollection("operation")
                        .insertOne(new Document()));
    }

    @Test
    void mongoConfigRejectsAppDbSameAsOrdb() {
        assertThrows(IllegalStateException.class,
                () -> MongoConfig.validateDbNames("ORDB", "DataCenter", "ORDB"));
        assertThrows(IllegalStateException.class,
                () -> MongoConfig.validateDbNames("ORDB", "DataCenter", "ordb"));
        assertThrows(IllegalStateException.class,
                () -> MongoConfig.validateDbNames("ORDB", "DataCenter", " "));
        MongoConfig.validateDbNames("ORDB", "DataCenter", "surgery_mobile");
    }

    // ---------- 患者归属 ----------

    @Test
    void ownsOperationRequiresPatientIdMatchWhenPresent() {
        Document binding = new Document("visitID", "V1")
                .append("patientID", "P1");
        assertTrue(PatientService.ownsOperation(binding,
                new Document("visitID", "V1").append("patientID", "P1")));
        // 住院号相同但患者不同（复用/串号）必须拒绝
        assertFalse(PatientService.ownsOperation(binding,
                new Document("visitID", "V1").append("patientID", "P2")));
        assertFalse(PatientService.ownsOperation(binding,
                new Document("visitID", "V2").append("patientID", "P1")));
        // 存量数据缺 patientID 时退回 visitID 判定
        assertTrue(PatientService.ownsOperation(binding,
                new Document("visitID", "V1")));
        assertTrue(PatientService.ownsOperation(
                new Document("visitID", "V1"),
                new Document("visitID", "V1").append("patientID", "P2")));
    }

    @Test
    void ownsRecordFiltersOtherPatientRecords() {
        Document binding = new Document("visitID", "V1")
                .append("patientID", "P1");
        assertFalse(PatientService.ownsRecord(binding,
                new Document("visitID", "V1").append("patientID", "P2")));
        assertTrue(PatientService.ownsRecord(binding,
                new Document("visitID", "V1").append("patientID", "P1")));
        // 旧记录无 patientID 兼容放行
        assertTrue(PatientService.ownsRecord(binding,
                new Document("visitID", "V1")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void bindRequiresIdCardLast4WhenSocialIdPresent() {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        MongoCollection<Document> coll = mock(MongoCollection.class);
        when(app.getCollection(anyString())).thenReturn(coll);
        Document op = new Document("visitID", "V1")
                .append("patientID", "P1")
                .append("patient", new Document("name", "王小明")
                        .append("socialId", "510000199001011234"));
        when(ordb.find(any(Query.class), eq(Document.class), eq("operation")))
                .thenReturn(List.of(op));
        PatientService svc = new PatientService(ordb, app,
                mock(ProgressService.class), mock(KnowledgeService.class),
                "", false);

        BindRequest noId = new BindRequest();
        noId.setVisitID("V1");
        noId.setName("王小明");
        // 仅住院号+姓名不得绑定
        assertThrows(SecurityException.class, () -> svc.bind(noId));

        BindRequest wrongId = new BindRequest();
        wrongId.setVisitID("V1");
        wrongId.setName("王小明");
        wrongId.setIdCardLast4("9999");
        assertThrows(SecurityException.class, () -> svc.bind(wrongId));

        BindRequest ok = new BindRequest();
        ok.setVisitID("V1");
        ok.setName("王小明");
        ok.setIdCardLast4("1234");
        Map<String, Object> out = svc.bind(ok);
        assertNotNull(out.get("token"));
    }

    // ---------- 会话过期与节流 ----------

    @Test
    void sessionExpiryFailClosed() {
        Instant now = Instant.parse("2026-12-25T00:00:00Z");
        assertTrue(SessionExpiry.isExpired(null, 12, now));
        assertTrue(SessionExpiry.isExpired(new Document(), 12, now));
        assertTrue(SessionExpiry.isExpired(
                new Document("createdAt", "not-a-time"), 12, now));
        // 旧记录无 expiresAt：按 createdAt+TTL
        assertTrue(SessionExpiry.isExpired(
                new Document("createdAt", "2026-12-24T00:00:00Z"), 12, now));
        assertFalse(SessionExpiry.isExpired(
                new Document("createdAt", "2026-12-24T20:00:00Z"), 12, now));
        // expiresAt 优先
        assertFalse(SessionExpiry.isExpired(new Document()
                .append("createdAt", "2026-01-01T00:00:00Z")
                .append("expiresAt", "2027-01-01T00:00:00Z"), 12, now));
    }

    @Test
    void loginThrottleLocksAfterRepeatedFailures() {
        LoginThrottle throttle = new LoginThrottle();
        for (int i = 0; i < 10; i++) throttle.recordFailure("doc1");
        assertThrows(SecurityException.class, () -> throttle.check("doc1"));
        throttle.check("doc2"); // 其他账号不受影响
        throttle.recordSuccess("doc1");
        throttle.check("doc1"); // 成功后清除
    }

    @Test
    void staffIdentityPrefersStaffIdOverName() {
        // 同名不同工号不是同一人
        assertFalse(StaffIdentity.samePerson("s1", "张三", "s2", "张三"));
        assertTrue(StaffIdentity.samePerson("s1", "张三", "s1", "李四"));
        // 无工号退回姓名
        assertTrue(StaffIdentity.samePerson(null, "张三", null, "张三"));
        assertFalse(StaffIdentity.samePerson(null, "张三", null, "李四"));
    }

    // ---------- 自审禁止 ----------

    @Test
    @SuppressWarnings("unchecked")
    void knowledgeCreatorCannotReviewOwnEntry() {
        MongoTemplate app = mock(MongoTemplate.class);
        MongoCollection<Document> coll = mock(MongoCollection.class);
        when(app.getCollection(anyString())).thenReturn(coll);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("knowledge_entries"))).thenReturn(new Document()
                .append("id", "c1").append("title", "t").append("body", "b")
                .append("stage", "guide").append("reviewStatus", "pending")
                .append("createdBy", "张三").append("createdByStaffId", "s1"));
        KnowledgeService knowledge = new KnowledgeService(app);
        ApiException e = assertThrows(ApiException.class,
                () -> knowledge.reviewEntry("c1", "张三", "s1",
                        Map.of("result", "approved")));
        assertEquals(403, e.getCode());
        // 同名不同工号可以审核
        Map<String, Object> out = knowledge.reviewEntry("c1", "张三", "s2",
                Map.of("result", "approved"));
        assertEquals("approved", out.get("reviewStatus"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void qualityRectifierCannotReviewOwnRectification() {
        MongoTemplate app = mock(MongoTemplate.class);
        StaffService staffService = mock(StaffService.class);
        MongoCollection<Document> coll = mock(MongoCollection.class);
        when(app.getCollection(anyString())).thenReturn(coll);
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三"));
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("quality_issues"))).thenReturn(new Document()
                .append("id", "q1").append("status", "rectified")
                .append("rectifiedBy", "张三")
                .append("rectifiedByStaffId", "s1"));
        QualityConsultService svc = new QualityConsultService(app,
                mock(PatientService.class), staffService);
        ApiException e = assertThrows(ApiException.class,
                () -> svc.reviewQualityIssue("token", "q1",
                        Map.of("result", "closed")));
        assertEquals(403, e.getCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void summarySaverCannotReviewOwnDraft() {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        StaffService staffService = mock(StaffService.class);
        PatientService patientService = mock(PatientService.class);
        MongoCollection<Document> coll = mock(MongoCollection.class);
        when(app.getCollection(anyString())).thenReturn(coll);
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s1").append("trueName", "张三"));
        when(patientService.findOperation("op1"))
                .thenReturn(new Document("_id", "op1"));
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_summary_drafts"))).thenReturn(new Document()
                .append("operId", "op1").append("content", "草稿")
                .append("savedBy", "张三").append("staffId", "s1"));
        StaffExtrasService extras = new StaffExtrasService(ordb, app,
                mock(ProgressService.class), staffService, patientService);
        ApiException e = assertThrows(ApiException.class,
                () -> extras.reviewSummaryDraft("token", "op1",
                        Map.of("result", "approved")));
        assertEquals(403, e.getCode());
    }

    // ---------- 待办认领排他与 id 白名单 ----------

    @Test
    void knownTaskIdWhitelist() {
        LocalDate today = LocalDate.of(2026, 12, 25);
        assertTrue(StaffExtrasService.isKnownTaskId(
                "staff-urgent-2026-12-25", today));
        assertTrue(StaffExtrasService.isKnownTaskId(
                "staff-pending-2026-12-24", today));
        assertTrue(StaffExtrasService.isKnownTaskId(
                "staff-check-64b64c2f4f1a2b3c4d5e6f01", today));
        assertTrue(StaffExtrasService.isKnownTaskId(
                "staff-handover-pending-abc-123", today));
        assertTrue(StaffExtrasService.isKnownTaskId(
                "staff-consult-pending-abc", today));
        // 未来日期与任意 id 拒绝（防预处理未来待办）
        assertFalse(StaffExtrasService.isKnownTaskId(
                "staff-urgent-2026-12-26", today));
        assertFalse(StaffExtrasService.isKnownTaskId("task-1", today));
        assertFalse(StaffExtrasService.isKnownTaskId(
                "staff-check-", today));
        assertFalse(StaffExtrasService.isKnownTaskId(null, today));
    }

    @Test
    @SuppressWarnings("unchecked")
    void processClaimedByOtherIs403() {
        MongoTemplate app = mock(MongoTemplate.class);
        StaffService staffService = mock(StaffService.class);
        MongoCollection<Document> coll = mock(MongoCollection.class);
        when(app.getCollection(anyString())).thenReturn(coll);
        when(staffService.requireStaff(anyString())).thenReturn(new Document()
                .append("staffId", "s2").append("trueName", "李四"));
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_task_processes"))).thenReturn(new Document()
                .append("taskId", "staff-check-op1")
                .append("status", "processing")
                .append("claimedBy", "张三").append("staffId", "s1"));
        StaffExtrasService extras = new StaffExtrasService(
                mock(MongoTemplate.class), app, mock(ProgressService.class),
                staffService, mock(PatientService.class));
        ApiException e = assertThrows(ApiException.class,
                () -> extras.processNotification(
                        "token", "staff-check-op1", null));
        assertEquals(403, e.getCode());
        assertThrows(ApiException.class,
                () -> extras.transferNotification("token", "staff-check-op1",
                        Map.of("toStaff", "王五")));
        // 任意 taskId 直接拒绝
        assertThrows(IllegalArgumentException.class,
                () -> extras.processNotification("token", "anything", null));
    }

    // ---------- 交接接收人 ----------

    @Test
    void handoverReceiverIdTakesPrecedenceOverName() {
        Document doc = new Document("toStaff", "张三")
                .append("toStaffId", "s1");
        assertTrue(StaffHandoverService.isReceiver(doc, "张三", "s1"));
        // 同名不同工号不得确认
        assertFalse(StaffHandoverService.isReceiver(doc, "张三", "s2"));
        // 旧记录无工号退回姓名
        Document legacy = new Document("toStaff", "张三");
        assertTrue(StaffHandoverService.isReceiver(legacy, "张三", "s2"));
        assertFalse(StaffHandoverService.isReceiver(legacy, "李四", "s2"));
    }

    // ---------- app-help 鉴权 ----------

    @Test
    void appHelpRequiresAuthAndDerivesRoleFromToken() {
        PatientService patient = mock(PatientService.class);
        StaffService staff = mock(StaffService.class);
        when(patient.requireBinding(anyString()))
                .thenThrow(new SecurityException("未登录"));
        when(staff.requireStaff(anyString()))
                .thenThrow(new SecurityException("未登录"));
        AppHelpController controller = new AppHelpController(
                new KnowledgeService(), LlmService.disabled(), patient, staff);
        // 未鉴权 401，且请求体自报 staff 无效
        assertEquals(401, controller.help(
                Map.of("question", "怎么用", "role", "staff"), null).getCode());
        assertEquals(401, controller.help(
                Map.of("question", "怎么用"), "bad-token").getCode());

        doReturn(new Document("staffId", "s1"))
                .when(staff).requireStaff("staff-token");
        var ok = controller.help(
                Map.of("question", "工作台怎么用"), "staff-token");
        assertEquals(0, ok.getCode());
    }
}
