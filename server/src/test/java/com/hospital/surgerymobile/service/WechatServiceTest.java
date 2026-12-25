package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 微信登录/绑定/订阅发送：mock HTTP 与 Mongo，不连真实微信与库。 */
class WechatServiceTest {

    /** 假 HTTP：按队列返回预置响应，记录请求 URL/体。 */
    static class FakeHttp implements WechatHttpClient {
        final Queue<String> getResponses = new ArrayDeque<>();
        final Queue<String> postResponses = new ArrayDeque<>();
        final List<String> getUrls = new java.util.ArrayList<>();
        final List<String> postUrls = new java.util.ArrayList<>();
        final List<String> postBodies = new java.util.ArrayList<>();

        @Override
        public String get(String url) {
            getUrls.add(url);
            String r = getResponses.poll();
            if (r == null) throw new WechatHttpException("无预置响应");
            return r;
        }

        @Override
        public String postJson(String url, String jsonBody) {
            postUrls.add(url);
            postBodies.add(jsonBody);
            String r = postResponses.poll();
            if (r == null) throw new WechatHttpException("无预置响应");
            return r;
        }
    }

    private MongoTemplate app;
    private MongoCollection<Document> collection;
    private PatientService patientService;
    private StaffService staffService;
    private FakeHttp http;
    private AtomicLong clock;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        app = mock(MongoTemplate.class);
        collection = mock(MongoCollection.class);
        patientService = mock(PatientService.class);
        staffService = mock(StaffService.class);
        http = new FakeHttp();
        clock = new AtomicLong(1_700_000_000_000L);
        when(app.getCollection(anyString())).thenReturn(collection);
    }

    private WechatService service(boolean pEnabled, String pId, String pSecret) {
        Map<String, WechatService.AppConfig> configs = new LinkedHashMap<>();
        configs.put("patient", new WechatService.AppConfig(pEnabled, pId, pSecret,
                "tplA,tplB",
                Map.of(WechatTemplates.KEY_CONSULT_REPLY, "tplConsult")));
        configs.put("staff", new WechatService.AppConfig(false, "", "", "", Map.of()));
        return new WechatService(app, http, patientService, staffService,
                configs, clock::get);
    }

    private WechatService readyService() {
        return service(true, "wxPatientAppId", "patient-secret");
    }

    @Test
    void loginNotEnabledOrMissingSecret501() {
        ApiException e1 = assertThrows(ApiException.class,
                () -> service(false, "id", "secret").login("patient", "code1"));
        assertEquals(501, e1.getCode());
        ApiException e2 = assertThrows(ApiException.class,
                () -> service(true, "", "").login("patient", "code1"));
        assertEquals(501, e2.getCode());
        assertTrue(http.getUrls.isEmpty(), "未配置不得调用微信接口");
        assertThrows(IllegalArgumentException.class,
                () -> readyService().login("patient", " "));
        assertThrows(IllegalArgumentException.class,
                () -> readyService().login("unknown", "code1"));
    }

    @Test
    void publicConfigNoSecret() {
        Map<String, Object> cfg = readyService().publicConfig("patient");
        assertEquals(true, cfg.get("wechatMiniEnabled"));
        assertEquals(List.of("tplA", "tplB", "tplConsult"),
                cfg.get("subscribeTemplates"));
        assertFalse(cfg.toString().contains("patient-secret"));
        assertFalse(cfg.toString().contains("wxPatientAppId"));
        Map<String, Object> staff = readyService().publicConfig("staff");
        assertEquals(false, staff.get("wechatMiniEnabled"));
    }

    @Test
    void jscodeErrcodeHandled() {
        http.getResponses.add("{\"errcode\":40029,\"errmsg\":\"invalid code\"}");
        ApiException e = assertThrows(ApiException.class,
                () -> readyService().login("patient", "badcode"));
        assertEquals(502, e.getCode());
        assertTrue(e.getMessage().contains("40029"));
        assertFalse(e.getMessage().contains("patient-secret"));
    }

    @Test
    void loginUnboundReturnsTicketAndCompleteBind() {
        WechatService svc = readyService();
        http.getResponses.add(
                "{\"openid\":\"openid-123456\",\"session_key\":\"sk-secret\"}");
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("wechat_bindings"))).thenReturn(null);
        Map<String, Object> out = svc.login("patient", "code1");
        assertEquals(true, out.get("needBind"));
        String ticket = (String) out.get("bindTicket");
        assertNotNull(ticket);
        assertFalse(out.toString().contains("openid-123456"));
        assertFalse(out.toString().contains("sk-secret"));

        // 票据落库只存哈希
        ArgumentCaptor<Document> cap = ArgumentCaptor.forClass(Document.class);
        verify(collection, atLeastOnce()).insertOne(cap.capture());
        Document ticketDoc = cap.getAllValues().stream()
                .filter(d -> d.containsKey("expiresAtMillis"))
                .findFirst().orElseThrow();
        assertEquals(WechatService.sha256(ticket), ticketDoc.getString("_id"));
        assertFalse(ticketDoc.toString().contains("sk-secret"));

        // 完成绑定
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("wechat_bind_tickets"))).thenReturn(ticketDoc);
        Map<String, Object> bound = svc.completeBind(ticket, "patient", "V100");
        assertEquals(true, bound.get("wechatBound"));

        // 已使用票据拒绝
        ticketDoc.append("used", true);
        assertThrows(IllegalArgumentException.class,
                () -> svc.completeBind(ticket, "patient", "V100"));

        // 过期票据拒绝
        ticketDoc.append("used", false);
        clock.addAndGet(WechatService.BIND_TICKET_TTL_MILLIS + 1);
        assertThrows(IllegalArgumentException.class,
                () -> svc.completeBind(ticket, "patient", "V100"));
    }

    @Test
    void loginBoundReturnsSession() {
        WechatService svc = readyService();
        http.getResponses.add("{\"openid\":\"openid-abc\",\"session_key\":\"sk\"}");
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("wechat_bindings"))).thenReturn(new Document()
                .append("app", "patient").append("openid", "openid-abc")
                .append("visitID", "V100").append("status", "active"));
        when(patientService.issueSessionForVisit("V100")).thenReturn(
                Map.of("token", "tok1", "profile", Map.of("visitID", "V100")));
        Map<String, Object> out = svc.login("patient", "code1");
        assertEquals(false, out.get("needBind"));
        assertEquals("tok1", out.get("token"));
        assertFalse(out.containsKey("bindTicket"));
    }

    @Test
    void accessTokenCachedAndRefreshedBeforeExpiry() {
        WechatService svc = readyService();
        http.getResponses.add(
                "{\"access_token\":\"tok-A\",\"expires_in\":7200}");
        assertEquals("tok-A", svc.accessToken("patient"));
        assertEquals("tok-A", svc.accessToken("patient"));
        assertEquals(1, http.getUrls.size(), "缓存期内不重复拉取");

        // 进入过期前 60 秒余量：刷新
        clock.addAndGet(7200_000L - 30_000L);
        http.getResponses.add(
                "{\"access_token\":\"tok-B\",\"expires_in\":7200}");
        assertEquals("tok-B", svc.accessToken("patient"));
        assertEquals(2, http.getUrls.size());
    }

    @Test
    void accessTokenErrcodeNotCached() {
        WechatService svc = readyService();
        http.getResponses.add("{\"errcode\":40125,\"errmsg\":\"invalid appsecret\"}");
        ApiException e = assertThrows(ApiException.class,
                () -> svc.accessToken("patient"));
        assertEquals(502, e.getCode());
        assertFalse(e.getMessage().contains("patient-secret"));
        http.getResponses.add("{\"access_token\":\"tok-A\",\"expires_in\":7200}");
        assertEquals("tok-A", svc.accessToken("patient"));
    }

    @Test
    void sendSubscribeSuccessAndLog() {
        WechatService svc = readyService();
        http.getResponses.add("{\"access_token\":\"tok-A\",\"expires_in\":7200}");
        http.postResponses.add("{\"errcode\":0,\"errmsg\":\"ok\"}");
        Map<String, Object> out = svc.sendSubscribe("patient", "openid-123456",
                "tplConsult", "pages/consult/index",
                WechatTemplates.consultReplyData(java.time.Instant.now()));
        assertEquals(true, out.get("sent"));
        assertTrue(http.postBodies.get(0).contains("\"template_id\":\"tplConsult\""));
        assertTrue(http.postBodies.get(0).contains("\"thing1\""));

        ArgumentCaptor<Document> cap = ArgumentCaptor.forClass(Document.class);
        verify(collection, atLeastOnce()).insertOne(cap.capture());
        Document log = cap.getAllValues().stream()
                .filter(d -> "success".equals(d.getString("status")))
                .findFirst().orElseThrow();
        assertEquals("ope***456", log.getString("openidMasked"));
        assertFalse(log.toString().contains("tok-A"));
        assertFalse(log.toString().contains("patient-secret"));
        assertFalse(log.toString().contains("openid-123456"));
    }

    @Test
    void sendSubscribeErrcodeReturnsFailedAndLogs() {
        WechatService svc = readyService();
        http.getResponses.add("{\"access_token\":\"tok-A\",\"expires_in\":7200}");
        http.postResponses.add(
                "{\"errcode\":43101,\"errmsg\":\"user refuse to accept the msg\"}");
        Map<String, Object> out = svc.sendSubscribe("patient", "openid-x",
                "tplConsult", null, Map.of("thing1", "提醒"));
        assertEquals(false, out.get("sent"));
        assertEquals(43101, out.get("errcode"));
        ArgumentCaptor<Document> cap = ArgumentCaptor.forClass(Document.class);
        verify(collection, atLeastOnce()).insertOne(cap.capture());
        assertTrue(cap.getAllValues().stream()
                .anyMatch(d -> "failed".equals(d.getString("status"))));
    }

    @Test
    void sendSubscribeTokenInvalidRetriesOnce() {
        WechatService svc = readyService();
        http.getResponses.add("{\"access_token\":\"tok-old\",\"expires_in\":7200}");
        http.postResponses.add("{\"errcode\":42001,\"errmsg\":\"access_token expired\"}");
        http.getResponses.add("{\"access_token\":\"tok-new\",\"expires_in\":7200}");
        http.postResponses.add("{\"errcode\":0,\"errmsg\":\"ok\"}");
        Map<String, Object> out = svc.sendSubscribe("patient", "openid-x",
                "tplConsult", null, Map.of("thing1", "提醒"));
        assertEquals(true, out.get("sent"));
        assertEquals(2, http.postUrls.size());
        assertTrue(http.postUrls.get(1).contains("tok-new"));
    }

    @Test
    void sendSubscribeNotConfigured501() {
        ApiException e = assertThrows(ApiException.class,
                () -> service(false, "", "").sendSubscribe("patient", "openid",
                        "tpl", null, Map.of()));
        assertEquals(501, e.getCode());
    }

    @Test
    void notifyConsultReplySkipsWhenNotReadyOrUnbound() {
        Map<String, Object> skipped = service(false, "", "")
                .notifyConsultReply("V100");
        assertEquals(false, skipped.get("sent"));
        assertEquals(true, skipped.get("skipped"));

        WechatService svc = readyService();
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("wechat_bindings"))).thenReturn(null);
        Map<String, Object> unbound = svc.notifyConsultReply("V100");
        assertEquals(true, unbound.get("skipped"));
        assertTrue(http.postUrls.isEmpty());
    }

    @Test
    void notifyConsultReplySendsWhenBound() {
        WechatService svc = readyService();
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("wechat_bindings"))).thenReturn(new Document()
                .append("app", "patient").append("visitID", "V100")
                .append("openid", "openid-123456").append("status", "active"));
        http.getResponses.add("{\"access_token\":\"tok-A\",\"expires_in\":7200}");
        http.postResponses.add("{\"errcode\":0,\"errmsg\":\"ok\"}");
        Map<String, Object> out = svc.notifyConsultReply("V100");
        assertEquals(true, out.get("sent"));
        assertTrue(http.postBodies.get(0).contains("tplConsult"));
    }

    @Test
    void unbindPatientDeletesBinding() {
        readyService().unbindPatient("V100");
        verify(collection, atLeastOnce()).deleteMany(any(Document.class));
    }

    // ---------- 微信手机号快速验证 ----------

    @Test
    void phoneNotConfigured501AndBadCode400() {
        ApiException e = assertThrows(ApiException.class,
                () -> service(false, "id", "secret")
                        .getPhoneNumber("code1", "1.2.3.4"));
        assertEquals(501, e.getCode());
        ApiException e2 = assertThrows(ApiException.class,
                () -> service(true, "", "").getPhoneNumber("code1", "1.2.3.4"));
        assertEquals(501, e2.getCode());
        assertThrows(IllegalArgumentException.class,
                () -> readyService().getPhoneNumber(" ", "1.2.3.4"));
        assertThrows(IllegalArgumentException.class,
                () -> readyService().getPhoneNumber("bad code!", "1.2.3.4"));
        assertTrue(http.getUrls.isEmpty() && http.postUrls.isEmpty(),
                "未配置/参数不合法不得调用微信接口");
        assertEquals(true, readyService().publicConfig("patient")
                .get("phoneNumberEnabled"));
        assertEquals(false, readyService().publicConfig("staff")
                .get("phoneNumberEnabled"));
    }

    @Test
    void phoneSuccessReturnsTicketAndClaimOnce() {
        WechatService svc = readyService();
        http.getResponses.add("{\"access_token\":\"tok-A\",\"expires_in\":7200}");
        http.postResponses.add("{\"errcode\":0,\"errmsg\":\"ok\",\"phone_info\":"
                + "{\"phoneNumber\":\"+8613800001234\","
                + "\"purePhoneNumber\":\"13800001234\",\"countryCode\":\"86\"}}");
        Map<String, Object> out = svc.getPhoneNumber("phonecode1", "1.2.3.4");
        assertEquals("13800001234", out.get("phoneNumber"));
        assertEquals("138****1234", out.get("maskedPhone"));
        assertEquals(true, out.get("phoneVerified"));
        String ticket = (String) out.get("phoneTicket");
        assertNotNull(ticket);
        assertTrue(http.postUrls.get(0).contains("getuserphonenumber"));
        assertTrue(http.postBodies.get(0).contains("phonecode1"));

        // 票据落库只存哈希与脱敏号，手机号全文不落库；审计同样脱敏
        ArgumentCaptor<Document> cap = ArgumentCaptor.forClass(Document.class);
        verify(collection, atLeastOnce()).insertOne(cap.capture());
        Document ticketDoc = cap.getAllValues().stream()
                .filter(d -> d.containsKey("maskedPhone"))
                .findFirst().orElseThrow();
        assertEquals(WechatService.sha256(ticket), ticketDoc.getString("_id"));
        assertFalse(ticketDoc.toString().contains("13800001234"));
        assertTrue(cap.getAllValues().stream()
                .noneMatch(d -> d.toString().contains("13800001234")));

        // 核销一次成功；已用/过期拒绝
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("wechat_phone_tickets"))).thenReturn(ticketDoc);
        assertEquals("138****1234", svc.claimPhoneTicket(ticket));
        ticketDoc.append("used", true);
        assertThrows(IllegalArgumentException.class,
                () -> svc.claimPhoneTicket(ticket));
        ticketDoc.append("used", false);
        clock.addAndGet(WechatService.PHONE_TICKET_TTL_MILLIS + 1);
        assertThrows(IllegalArgumentException.class,
                () -> svc.claimPhoneTicket(ticket));
    }

    @Test
    void phoneErrcodeAndInvalidPhoneAre502() {
        WechatService svc = readyService();
        http.getResponses.add("{\"access_token\":\"tok-A\",\"expires_in\":7200}");
        http.postResponses.add(
                "{\"errcode\":40029,\"errmsg\":\"invalid code 13800001234\"}");
        ApiException e = assertThrows(ApiException.class,
                () -> svc.getPhoneNumber("badcode", "1.2.3.4"));
        assertEquals(502, e.getCode());
        assertTrue(e.getMessage().contains("40029"));
        assertFalse(e.getMessage().contains("13800001234"), "errmsg 中手机号须脱敏");
        assertFalse(e.getMessage().contains("patient-secret"));

        http.postResponses.add("{\"errcode\":0,\"phone_info\":"
                + "{\"purePhoneNumber\":\"12345\"}}");
        ApiException e2 = assertThrows(ApiException.class,
                () -> svc.getPhoneNumber("code2", "1.2.3.4"));
        assertEquals(502, e2.getCode());
    }

    @Test
    void phoneTokenInvalidRetriesOnce() {
        WechatService svc = readyService();
        http.getResponses.add("{\"access_token\":\"tok-old\",\"expires_in\":7200}");
        http.postResponses.add("{\"errcode\":42001,\"errmsg\":\"access_token expired\"}");
        http.getResponses.add("{\"access_token\":\"tok-new\",\"expires_in\":7200}");
        http.postResponses.add("{\"errcode\":0,\"phone_info\":"
                + "{\"purePhoneNumber\":\"13900005678\"}}");
        Map<String, Object> out = svc.getPhoneNumber("code1", "1.2.3.4");
        assertEquals("139****5678", out.get("maskedPhone"));
        assertEquals(2, http.postUrls.size());
        assertTrue(http.postUrls.get(1).contains("tok-new"));
    }

    @Test
    void phoneRateLimitPerClient429() {
        WechatService svc = readyService();
        http.getResponses.add("{\"access_token\":\"tok-A\",\"expires_in\":7200}");
        for (int i = 0; i < WechatService.PHONE_RATE_MAX_PER_CLIENT; i++) {
            http.postResponses.add("{\"errcode\":0,\"phone_info\":"
                    + "{\"purePhoneNumber\":\"13800001234\"}}");
            svc.getPhoneNumber("code" + i, "1.2.3.4");
        }
        int postsBefore = http.postUrls.size();
        ApiException e = assertThrows(ApiException.class,
                () -> svc.getPhoneNumber("codeX", "1.2.3.4"));
        assertEquals(429, e.getCode());
        assertEquals(postsBefore, http.postUrls.size(), "超限不得再调用微信（计费）");
        // 其它来源不受单来源上限影响
        http.postResponses.add("{\"errcode\":0,\"phone_info\":"
                + "{\"purePhoneNumber\":\"13800001234\"}}");
        assertEquals(true, svc.getPhoneNumber("codeY", "5.6.7.8")
                .get("phoneVerified"));
    }

    @Test
    void normalizeAndMaskPhone() {
        assertEquals("13800001234", WechatService.normalizePhone("+8613800001234"));
        assertEquals("13800001234", WechatService.normalizePhone("8613800001234"));
        assertEquals("13800001234", WechatService.normalizePhone("138 0000 1234"));
        assertNull(WechatService.normalizePhone("12345"));
        assertNull(WechatService.normalizePhone(null));
        assertEquals("138****1234", WechatService.maskPhone("13800001234"));
        assertEquals("***", WechatService.maskPhone("123"));
    }
}
