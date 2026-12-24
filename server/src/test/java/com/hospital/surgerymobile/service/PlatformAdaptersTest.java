package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 企业微信/钉钉适配：mock HTTP 与 Mongo，不连真实平台与库。 */
class PlatformAdaptersTest {

    private MongoTemplate app;
    private MongoCollection<Document> collection;
    private StaffService staffService;
    private WechatServiceTest.FakeHttp http;
    private AtomicLong clock;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        app = mock(MongoTemplate.class);
        collection = mock(MongoCollection.class);
        staffService = mock(StaffService.class);
        http = new WechatServiceTest.FakeHttp();
        clock = new AtomicLong(1_700_000_000_000L);
        when(app.getCollection(anyString())).thenReturn(collection);
    }

    private WecomService wecom(boolean enabled, String corpId, String secret,
                               String agentId) {
        return new WecomService(app, http, staffService,
                new AbstractStaffPlatformService.Config(
                        enabled, corpId, "", secret, agentId),
                clock::get);
    }

    private WecomService readyWecom() {
        return wecom(true, "wwCorpId", "wecom-secret", "1000002");
    }

    private DingtalkService dingtalk(boolean enabled, String appKey,
                                     String appSecret, String agentId) {
        return new DingtalkService(app, http, staffService,
                new AbstractStaffPlatformService.Config(
                        enabled, "dingCorpId", appKey, appSecret, agentId),
                clock::get);
    }

    private DingtalkService readyDingtalk() {
        return dingtalk(true, "dingAppKey", "ding-secret", "123456789");
    }

    @Test
    void loginNotEnabledOrMissingParams501() {
        ApiException e1 = assertThrows(ApiException.class,
                () -> wecom(false, "corp", "secret", "1").login("code1"));
        assertEquals(501, e1.getCode());
        ApiException e2 = assertThrows(ApiException.class,
                () -> wecom(true, "", "", "1").login("code1"));
        assertEquals(501, e2.getCode());
        ApiException e3 = assertThrows(ApiException.class,
                () -> dingtalk(false, "key", "secret", "1").login("code1"));
        assertEquals(501, e3.getCode());
        ApiException e4 = assertThrows(ApiException.class,
                () -> dingtalk(true, "", "", "1").login("code1"));
        assertEquals(501, e4.getCode());
        assertTrue(http.getUrls.isEmpty() && http.postUrls.isEmpty(),
                "未配置不得调用平台接口");
        assertThrows(IllegalArgumentException.class,
                () -> readyWecom().login(" "));
    }

    @Test
    void publicStatusNoSecret() {
        Map<String, Object> w = readyWecom().publicStatus();
        assertEquals(true, w.get("enabled"));
        assertEquals("wwCorpId", w.get("corpId"));
        assertFalse(w.toString().contains("wecom-secret"));
        Map<String, Object> d = readyDingtalk().publicStatus();
        assertEquals(true, d.get("enabled"));
        assertFalse(d.toString().contains("ding-secret"));
        assertFalse(d.toString().contains("dingAppKey"));
        assertEquals(false, wecom(false, "c", "s", "1")
                .publicStatus().get("enabled"));
    }

    @Test
    void wecomExchangeErrcodeHandled() {
        http.getResponses.add(
                "{\"errcode\":0,\"access_token\":\"tok1\",\"expires_in\":7200}");
        http.getResponses.add(
                "{\"errcode\":40029,\"errmsg\":\"invalid code\"}");
        ApiException e = assertThrows(ApiException.class,
                () -> readyWecom().login("badcode"));
        assertEquals(502, e.getCode());
        assertTrue(e.getMessage().contains("40029"));
        assertFalse(e.getMessage().contains("wecom-secret"));
        assertFalse(e.getMessage().contains("tok1"));
    }

    @Test
    void wecomExternalUserRejected() {
        http.getResponses.add(
                "{\"errcode\":0,\"access_token\":\"tok1\",\"expires_in\":7200}");
        http.getResponses.add("{\"errcode\":0,\"openid\":\"ext-openid\"}");
        ApiException e = assertThrows(ApiException.class,
                () -> readyWecom().login("code1"));
        assertEquals(502, e.getCode());
        assertFalse(e.getMessage().contains("ext-openid"));
    }

    @Test
    void wecomLoginUnboundTicketAndBind() {
        WecomService svc = readyWecom();
        http.getResponses.add(
                "{\"errcode\":0,\"access_token\":\"tok1\",\"expires_in\":7200}");
        http.getResponses.add("{\"errcode\":0,\"userid\":\"zhangsan\"}");
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("platform_bindings"))).thenReturn(null);
        Map<String, Object> out = svc.login("code1");
        assertEquals(true, out.get("needBind"));
        assertEquals("wecom", out.get("platform"));
        String ticket = (String) out.get("bindTicket");
        assertNotNull(ticket);
        assertFalse(out.toString().contains("zhangsan"));

        ArgumentCaptor<Document> cap = ArgumentCaptor.forClass(Document.class);
        verify(collection, atLeastOnce()).insertOne(cap.capture());
        Document ticketDoc = cap.getAllValues().stream()
                .filter(d -> d.containsKey("expiresAtMillis"))
                .findFirst().orElseThrow();
        assertEquals(AbstractStaffPlatformService.sha256(ticket),
                ticketDoc.getString("_id"));
        assertEquals("wecom", ticketDoc.getString("platform"));

        // 票据不属于钉钉：返回 null 交由其他平台
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("platform_bind_tickets"))).thenReturn(ticketDoc);
        assertNull(readyDingtalk().tryCompleteBind(ticket, "S100"));
        // 本平台完成绑定
        Map<String, Object> bound = svc.tryCompleteBind(ticket, "S100");
        assertEquals(true, bound.get("platformBound"));
        assertEquals("wecom", bound.get("platform"));
        // 已用票据拒绝
        ticketDoc.append("used", true);
        assertThrows(IllegalArgumentException.class,
                () -> svc.tryCompleteBind(ticket, "S100"));
        // 过期票据拒绝
        ticketDoc.append("used", false)
                .append("expiresAtMillis", clock.get() - 1);
        assertThrows(IllegalArgumentException.class,
                () -> svc.tryCompleteBind(ticket, "S100"));
        // 查无此票返回 null
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("platform_bind_tickets"))).thenReturn(null);
        assertNull(svc.tryCompleteBind("unknown-ticket", "S100"));
    }

    @Test
    void dingtalkLoginBoundIssuesSession() {
        DingtalkService svc = readyDingtalk();
        http.getResponses.add(
                "{\"errcode\":0,\"access_token\":\"dtok\",\"expires_in\":7200}");
        http.postResponses.add(
                "{\"errcode\":0,\"result\":{\"userid\":\"lisi\"}}");
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("platform_bindings"))).thenReturn(new Document()
                .append("platform", "dingtalk")
                .append("externalId", "lisi")
                .append("staffId", "S200")
                .append("status", "active"));
        when(staffService.issueSessionForStaff("S200"))
                .thenReturn(Map.of("token", "staff-token"));
        Map<String, Object> out = svc.login("authcode");
        assertEquals(false, out.get("needBind"));
        assertEquals("staff-token", out.get("token"));
        assertEquals("dingtalk", out.get("platform"));
        assertFalse(out.toString().contains("lisi"));
    }

    @Test
    void dingtalkExchangeErrcodeHandled() {
        http.getResponses.add(
                "{\"errcode\":0,\"access_token\":\"dtok\",\"expires_in\":7200}");
        http.postResponses.add(
                "{\"errcode\":40078,\"errmsg\":\"invalid code\"}");
        ApiException e = assertThrows(ApiException.class,
                () -> readyDingtalk().login("badcode"));
        assertEquals(502, e.getCode());
        assertTrue(e.getMessage().contains("40078"));
        assertFalse(e.getMessage().contains("ding-secret"));
    }

    @Test
    void tokenCachedAndRefreshedBeforeExpiry() {
        WecomService svc = readyWecom();
        http.getResponses.add(
                "{\"errcode\":0,\"access_token\":\"tok1\",\"expires_in\":7200}");
        http.getResponses.add("{\"errcode\":0,\"userid\":\"zhangsan\"}");
        http.getResponses.add("{\"errcode\":0,\"userid\":\"zhangsan\"}");
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("platform_bindings"))).thenReturn(null);
        svc.login("code1");
        svc.login("code2");
        long tokenCalls = http.getUrls.stream()
                .filter(u -> u.contains("gettoken")).count();
        assertEquals(1, tokenCalls, "token 应缓存复用");
        // 推进到过期前 30 秒内（余量 60 秒）：应刷新
        clock.addAndGet(7200_000L - 30_000L);
        http.getResponses.add(
                "{\"errcode\":0,\"access_token\":\"tok2\",\"expires_in\":7200}");
        http.getResponses.add("{\"errcode\":0,\"userid\":\"zhangsan\"}");
        svc.login("code3");
        tokenCalls = http.getUrls.stream()
                .filter(u -> u.contains("gettoken")).count();
        assertEquals(2, tokenCalls, "临近过期应刷新 token");
    }

    @Test
    void notifySkippedWhenNotReadyOrUnbound() {
        Map<String, Object> out = wecom(false, "c", "s", "1")
                .notifyStaff("S100", "标题", "内容", null);
        assertEquals(false, out.get("sent"));
        assertEquals(true, out.get("skipped"));
        // 未配置 agent-id 跳过
        out = wecom(true, "corp", "secret", "")
                .notifyStaff("S100", "标题", "内容", null);
        assertEquals(true, out.get("skipped"));
        // 已启用但未绑定跳过，且不调用平台
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("platform_bindings"))).thenReturn(null);
        out = readyDingtalk().notifyStaff("S100", "标题", "内容", null);
        assertEquals(true, out.get("skipped"));
        assertTrue(http.getUrls.isEmpty() && http.postUrls.isEmpty());
    }

    @Test
    void wecomNotifySuccessAndLogMasked() {
        WecomService svc = readyWecom();
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("platform_bindings"))).thenReturn(new Document()
                .append("platform", "wecom")
                .append("externalId", "zhangsan")
                .append("staffId", "S100")
                .append("status", "active"));
        http.getResponses.add(
                "{\"errcode\":0,\"access_token\":\"tok1\",\"expires_in\":7200}");
        http.postResponses.add("{\"errcode\":0,\"errmsg\":\"ok\"}");
        Map<String, Object> out = svc.notifyStaff("S100", "交接班待确认",
                "请及时确认", "https://example.invalid/handover");
        assertEquals(true, out.get("sent"));
        assertTrue(http.postBodies.get(0).contains("\"msgtype\":\"textcard\""));
        assertTrue(http.postBodies.get(0).contains("\"touser\":\"zhangsan\""));

        ArgumentCaptor<Document> cap = ArgumentCaptor.forClass(Document.class);
        verify(collection, atLeastOnce()).insertOne(cap.capture());
        Document log = cap.getAllValues().stream()
                .filter(d -> "wecom".equals(d.getString("platform"))
                        && d.containsKey("externalIdMasked"))
                .findFirst().orElseThrow();
        assertEquals("success", log.getString("status"));
        assertFalse(log.toString().contains("zhangsan"));
        assertFalse(log.toString().contains("tok1"));
        assertFalse(log.toString().contains("请及时确认"));
    }

    @Test
    void dingtalkNotifyFailureAndTokenRetry() {
        DingtalkService svc = readyDingtalk();
        when(app.findOne(any(Query.class), eq(Document.class),
                eq("platform_bindings"))).thenReturn(new Document()
                .append("platform", "dingtalk")
                .append("externalId", "lisi")
                .append("staffId", "S200")
                .append("status", "active"));
        // 首次发送 token 失效 -> 清缓存重拉 -> 重试成功
        http.getResponses.add(
                "{\"errcode\":0,\"access_token\":\"dtok1\",\"expires_in\":7200}");
        http.postResponses.add(
                "{\"errcode\":40014,\"errmsg\":\"invalid access_token\"}");
        http.getResponses.add(
                "{\"errcode\":0,\"access_token\":\"dtok2\",\"expires_in\":7200}");
        http.postResponses.add("{\"errcode\":0,\"task_id\":42}");
        Map<String, Object> out = svc.notifyStaff("S200", "待办提醒",
                "有新的待办", null);
        assertEquals(true, out.get("sent"));
        assertEquals(2, http.postUrls.size());
        assertTrue(http.postBodies.get(0).contains("\"msgtype\":\"text\""));

        // 平台返回业务错误：sent=false 不抛异常
        http.postResponses.add(
                "{\"errcode\":60011,\"errmsg\":\"no permission\"}");
        out = svc.notifyStaff("S200", "待办提醒", "有新的待办", null);
        assertEquals(false, out.get("sent"));
        assertEquals(60011, out.get("errcode"));
    }

    @Test
    void notifyFacadeAnyAndDetailUrl() {
        PlatformNotifyService facade = new PlatformNotifyService(
                wecom(false, "c", "s", "1"), dingtalk(false, "k", "s", "1"),
                "https://example.invalid/staff/", true);
        Map<String, Object> out = facade.notifyStaffAny("S100", "标题",
                "内容", facade.detailUrl("/handover"));
        assertEquals(true, ((Map<?, ?>) out.get("wecom")).get("skipped"));
        assertEquals(true, ((Map<?, ?>) out.get("dingtalk")).get("skipped"));
        assertEquals("https://example.invalid/staff/handover",
                facade.detailUrl("/handover"));
        assertThrows(IllegalArgumentException.class,
                () -> facade.notifyStaff("feishu", "S100", "t", "c", null));
        Map<String, Object> statuses = facade.publicStatuses();
        assertTrue(statuses.containsKey("wecom"));
        assertTrue(statuses.containsKey("dingtalk"));
    }
}
