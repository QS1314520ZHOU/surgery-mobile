package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.BindRequest;
import com.hospital.surgerymobile.model.LoginRequest;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 演示通道开关：demoCode / 医护演示密码默认关闭，
 * 仅显式开启且配置了演示值才生效；凭证错误 401、参数错误 400。
 */
class DemoCodeSwitchTest {

    private PatientService patientService(boolean demoEnabled, String mockCode) {
        return new PatientService(mock(MongoTemplate.class),
                mock(MongoTemplate.class), mock(ProgressService.class),
                mock(KnowledgeService.class), mockCode, demoEnabled);
    }

    private BindRequest bindReq(String smsCode) {
        BindRequest req = new BindRequest();
        req.setVisitID("V1001");
        req.setName("张三");
        req.setSmsCode(smsCode);
        return req;
    }

    @Test
    void sendSmsDefaultOffReturns501WithoutDemoCode() {
        // 即使配置了演示码，开关关闭也不返回
        ApiException e = assertThrows(ApiException.class,
                () -> patientService(false, "654321").sendSms(bindReq(null)));
        assertEquals(501, e.getCode());
        // 开关开启但未配置演示码，同样不返回
        ApiException e2 = assertThrows(ApiException.class,
                () -> patientService(true, "").sendSms(bindReq(null)));
        assertEquals(501, e2.getCode());
    }

    @Test
    void sendSmsDemoOnReturnsDemoCode() {
        Map<String, Object> out = patientService(true, "654321")
                .sendSms(bindReq(null));
        assertEquals("654321", out.get("demoCode"));
    }

    @Test
    void sendSmsValidatesIdentity() {
        PatientService svc = patientService(true, "654321");
        assertThrows(IllegalArgumentException.class, () -> svc.sendSms(null));
        BindRequest noVisit = bindReq(null);
        noVisit.setVisitID(" ");
        assertThrows(IllegalArgumentException.class, () -> svc.sendSms(noVisit));
        BindRequest badId = bindReq(null);
        badId.setIdCardLast4("12");
        assertThrows(IllegalArgumentException.class, () -> svc.sendSms(badId));
    }

    @Test
    void bindWithSmsCodeWhenDemoOffIs501NotAccepted() {
        ApiException e = assertThrows(ApiException.class,
                () -> patientService(false, "654321").bind(bindReq("654321")));
        assertEquals(501, e.getCode());
    }

    @Test
    void bindWrongDemoCodeIs401() {
        assertThrows(SecurityException.class,
                () -> patientService(true, "654321").bind(bindReq("000000")));
    }

    @Test
    void bindNullAndBadIdentityAre400() {
        PatientService svc = patientService(false, "");
        assertThrows(IllegalArgumentException.class, () -> svc.bind(null));
        BindRequest req = bindReq(null);
        req.setName("");
        assertThrows(IllegalArgumentException.class, () -> svc.bind(req));
    }

    @SuppressWarnings("unchecked")
    private StaffService staffService(boolean demoEnabled, String demoPassword) {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        Document account = new Document()
                .append("loginName", "doc1")
                .append("trueName", "李医生")
                .append("canLogin", true)
                .append("pwd", "NOT-THE-PASSWORD-HASH");
        when(ordb.findOne(any(Query.class), eq(Document.class), eq("account")))
                .thenReturn(account);
        MongoCollection<Document> sessions = mock(MongoCollection.class);
        when(app.getCollection("staff_sessions")).thenReturn(sessions);
        return new StaffService(ordb, app, mock(ProgressService.class),
                mock(PatientService.class), demoPassword, demoEnabled);
    }

    private LoginRequest loginReq(String password) {
        LoginRequest req = new LoginRequest();
        req.setLoginName("doc1");
        req.setPassword(password);
        return req;
    }

    @Test
    void staffDemoPasswordDefaultOffRejected() {
        // 配置了演示密码但开关关闭：不生效，凭证错误 401
        assertThrows(SecurityException.class,
                () -> staffService(false, "demo-pass").login(loginReq("demo-pass")));
    }

    @Test
    void staffDemoPasswordOnAccepted() {
        Map<String, Object> out = staffService(true, "demo-pass")
                .login(loginReq("demo-pass"));
        assertNotNull(out.get("token"));
    }

    @Test
    void staffLoginValidationAndCredentialCodes() {
        StaffService svc = staffService(false, "");
        assertThrows(IllegalArgumentException.class, () -> svc.login(null));
        assertThrows(IllegalArgumentException.class,
                () -> svc.login(loginReq("")));
        LoginRequest noName = loginReq("x");
        noName.setLoginName(" ");
        assertThrows(IllegalArgumentException.class, () -> svc.login(noName));
        // 密码错误是凭证错误（401），不是参数错误（400）
        assertThrows(SecurityException.class,
                () -> svc.login(loginReq("wrong")));
    }

    @Test
    void scheduleBadDateIs400() {
        StaffService svc = staffService(false, "");
        // requireStaff 先行：无 token 是 401；日期校验在登录后，
        // 这里用 mock 会话走通 requireStaff 再验日期。
        MongoTemplate app = mock(MongoTemplate.class);
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("staff_sessions")))
                .thenReturn(new Document().append("staffId", "doc1")
                        .append("createdAt", java.time.Instant.now().toString()));
        StaffService withSession = new StaffService(mock(MongoTemplate.class),
                app, mock(ProgressService.class), mock(PatientService.class),
                "", false);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> withSession.schedule("token", "2026/01/01"));
        assertTrue(e.getMessage().contains("yyyy-MM-dd"));
        assertThrows(SecurityException.class,
                () -> svc.schedule(null, "2026-01-01"));
    }

    @Test
    void patientProgressNotFound404AndOtherPatient403() {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        when(app.findOne(any(Query.class), eq(Document.class), eq("bindings")))
                .thenReturn(new Document().append("visitID", "V1")
                        .append("createdAt", java.time.Instant.now().toString()));
        MongoCollection<Document> bindings = mock(MongoCollection.class);
        when(app.getCollection("bindings")).thenReturn(bindings);
        PatientService svc = new PatientService(ordb, app,
                mock(ProgressService.class), mock(KnowledgeService.class),
                "", false);
        when(ordb.findOne(any(Query.class), eq(Document.class),
                eq("operation"))).thenReturn(null);
        ApiException notFound = assertThrows(ApiException.class,
                () -> svc.progressOf("token", "op-x"));
        assertEquals(404, notFound.getCode());

        when(ordb.findOne(any(Query.class), eq(Document.class),
                eq("operation")))
                .thenReturn(new Document().append("visitID", "V2"));
        ApiException forbidden = assertThrows(ApiException.class,
                () -> svc.progressOf("token", "op-y"));
        assertEquals(403, forbidden.getCode());
    }

    // ---------- 微信手机号快速验证绑定 ----------

    @SuppressWarnings("unchecked")
    private PatientService bindService(Document patient) {
        MongoTemplate ordb = mock(MongoTemplate.class);
        MongoTemplate app = mock(MongoTemplate.class);
        MongoCollection<Document> coll = mock(MongoCollection.class);
        when(app.getCollection(anyString())).thenReturn(coll);
        Document op = new Document("visitID", "V1001")
                .append("patientID", "P1").append("patient", patient);
        when(ordb.find(any(Query.class), eq(Document.class), eq("operation")))
                .thenReturn(List.of(op));
        // 演示短信关闭：免短信只能靠微信手机号票据核销结果
        return new PatientService(ordb, app, mock(ProgressService.class),
                mock(KnowledgeService.class), "", false);
    }

    @Test
    void bindWithWechatPhoneSkipsSmsButKeepsIdCardCheck() {
        PatientService svc = bindService(new Document("name", "张三")
                .append("socialId", "510000199001011234"));
        BindRequest wrongId = bindReq(null);
        wrongId.setIdCardLast4("9999");
        // 手机号已验证不免身份证后四位
        assertThrows(SecurityException.class,
                () -> svc.bind(wrongId, "138****1234"));
        BindRequest noId = bindReq(null);
        assertThrows(SecurityException.class,
                () -> svc.bind(noId, "138****1234"));

        BindRequest ok = bindReq(null);
        ok.setIdCardLast4("1234");
        Map<String, Object> out = svc.bind(ok, "138****1234");
        assertNotNull(out.get("token"));
        assertEquals(true, out.get("phoneVerified"));
        assertEquals("138****1234", out.get("maskedPhone"));

        // 已验证又填短信验证码：拒绝，避免双通道口径含糊
        BindRequest both = bindReq("123456");
        both.setIdCardLast4("1234");
        assertThrows(IllegalArgumentException.class,
                () -> svc.bind(both, "138****1234"));
    }

    @Test
    void bindWithWechatPhoneFallbackWhenNoSocialId() {
        PatientService svc = bindService(new Document("name", "张三"));
        BindRequest req = bindReq(null);
        req.setIdCardLast4("1234");
        // 无身份证存量记录：无短信无微信手机号不得绑定
        assertThrows(SecurityException.class, () -> svc.bind(req));
        Map<String, Object> out = svc.bind(req, "138****1234");
        assertNotNull(out.get("token"));
    }
}
