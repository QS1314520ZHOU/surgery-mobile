package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.BindRequest;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.result.UpdateResult;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 可插拔短信适配层：阿里云/腾讯云/院内 HTTP 三家 provider mock HTTP
 * 不真发；验证码生成/存储（只存哈希）/过期/限流/校验/消费在自有库统一实现。
 */
class SmsAdapterTest {

    private static final String PHONE = "13812341234";
    private static final SmsProvider.SmsMessage MESSAGE =
            new SmsProvider.SmsMessage(PHONE, "654321", 5, "patient_bind");

    /** 记录请求、按队列返回响应的假 HTTP。 */
    static final class FakeHttp implements SmsHttpClient {
        final List<Request> requests = new ArrayList<>();
        Function<Request, Response> handler =
                r -> new Response(200, "{}");

        @Override
        public Response execute(Request request) {
            requests.add(request);
            return handler.apply(request);
        }
    }

    private SmsProperties props(String provider) {
        SmsProperties p = new SmsProperties();
        p.provider = provider;
        p.signName = "市第一医院";
        p.templateCode = "SMS_1001";
        return p;
    }

    // ---------- 阿里云 ----------

    @Test
    void aliyunSendSignsAndParsesOk() throws Exception {
        SmsProperties p = props("aliyun");
        p.aliyunAccessKeyId = "ak-id";
        p.aliyunAccessKeySecret = "ak-secret";
        p.aliyunTemplateParamMinutes = "minutes";
        FakeHttp http = new FakeHttp();
        http.handler = r -> new SmsHttpClient.Response(200,
                "{\"Code\":\"OK\",\"BizId\":\"biz-1\",\"RequestId\":\"req-1\"}");
        AliyunSmsProvider provider = new AliyunSmsProvider(p, http,
                () -> 1_700_000_000_000L);
        SmsProvider.SmsSendResult result = provider.send(MESSAGE);
        assertEquals("biz-1", result.getMessageId());
        assertEquals(1, http.requests.size());
        SmsHttpClient.Request req = http.requests.get(0);
        assertEquals("https://dysmsapi.aliyuncs.com/", req.getUrl());
        assertFalse(req.getBody().contains("ak-secret"));
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : req.getBody().split("&")) {
            int eq = pair.indexOf('=');
            params.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        assertEquals("SendSms", params.get("Action"));
        assertEquals(PHONE, params.get("PhoneNumbers"));
        assertEquals("市第一医院", params.get("SignName"));
        assertEquals("SMS_1001", params.get("TemplateCode"));
        assertTrue(params.get("TemplateParam").contains("\"code\":\"654321\""));
        assertTrue(params.get("TemplateParam").contains("\"minutes\":\"5\""));
        String signature = params.remove("Signature");
        assertEquals(AliyunSmsProvider.sign(params, "ak-secret"), signature);
    }

    @Test
    void aliyunFailureIs502AndSanitized() {
        SmsProperties p = props("aliyun");
        p.aliyunAccessKeyId = "ak-id";
        p.aliyunAccessKeySecret = "ak-secret";
        FakeHttp http = new FakeHttp();
        http.handler = r -> new SmsHttpClient.Response(400,
                "{\"Code\":\"isv.BUSINESS_LIMIT_CONTROL\","
                        + "\"Message\":\"触发流控 " + PHONE + " 654321\"}");
        ApiException e = assertThrows(ApiException.class,
                () -> new AliyunSmsProvider(p, http).send(MESSAGE));
        assertEquals(502, e.getCode());
        assertTrue(e.getMessage().contains("isv.BUSINESS_LIMIT_CONTROL"));
        assertFalse(e.getMessage().contains(PHONE));
        assertFalse(e.getMessage().contains("654321"));
    }

    @Test
    void aliyunMissingConfigIs501WithoutHttpCall() {
        FakeHttp http = new FakeHttp();
        AliyunSmsProvider provider = new AliyunSmsProvider(props("aliyun"), http);
        assertFalse(provider.configured());
        ApiException e = assertThrows(ApiException.class, () -> provider.send(MESSAGE));
        assertEquals(501, e.getCode());
        assertTrue(e.getMessage().contains("SMS_ALIYUN_ACCESS_KEY_ID"));
        assertTrue(http.requests.isEmpty());
    }

    // ---------- 腾讯云 ----------

    @Test
    void tencentSendSignsTc3AndParsesOk() {
        SmsProperties p = props("tencent");
        p.tencentSecretId = "secret-id";
        p.tencentSecretKey = "secret-key";
        p.tencentSdkAppId = "1400006666";
        p.tencentTemplateParams = "code,minutes";
        FakeHttp http = new FakeHttp();
        http.handler = r -> new SmsHttpClient.Response(200,
                "{\"Response\":{\"SendStatusSet\":[{\"Code\":\"Ok\","
                        + "\"SerialNo\":\"serial-1\"}],\"RequestId\":\"req-1\"}}");
        TencentSmsProvider provider = new TencentSmsProvider(p, http,
                () -> 1_700_000_000_000L);
        SmsProvider.SmsSendResult result = provider.send(MESSAGE);
        assertEquals("serial-1", result.getMessageId());
        SmsHttpClient.Request req = http.requests.get(0);
        assertTrue(req.getBody().contains("\"PhoneNumberSet\":[\"+86" + PHONE + "\"]"));
        assertTrue(req.getBody().contains("\"TemplateParamSet\":[\"654321\",\"5\"]"));
        assertTrue(req.getBody().contains("\"SmsSdkAppId\":\"1400006666\""));
        String auth = req.getHeaders().get("Authorization");
        assertTrue(auth.startsWith("TC3-HMAC-SHA256 Credential=secret-id/"));
        assertTrue(auth.contains("/sms/tc3_request"));
        assertTrue(auth.contains("SignedHeaders=content-type;host"));
        assertFalse(auth.contains("secret-key"));
        assertFalse(req.getBody().contains("secret-key"));
        assertEquals("SendSms", req.getHeaders().get("X-TC-Action"));
        assertEquals("2021-01-11", req.getHeaders().get("X-TC-Version"));
    }

    @Test
    void tencentErrorAndNonOkAre502() {
        SmsProperties p = props("tencent");
        p.tencentSecretId = "secret-id";
        p.tencentSecretKey = "secret-key";
        p.tencentSdkAppId = "1400006666";
        FakeHttp http = new FakeHttp();
        http.handler = r -> new SmsHttpClient.Response(200,
                "{\"Response\":{\"Error\":{\"Code\":\"AuthFailure.SignatureFailure\","
                        + "\"Message\":\"签名错误\"},\"RequestId\":\"req-1\"}}");
        ApiException e = assertThrows(ApiException.class,
                () -> new TencentSmsProvider(p, http).send(MESSAGE));
        assertEquals(502, e.getCode());
        assertTrue(e.getMessage().contains("AuthFailure.SignatureFailure"));

        http.handler = r -> new SmsHttpClient.Response(200,
                "{\"Response\":{\"SendStatusSet\":[{\"Code\":\"LimitExceeded.PhoneNumberThirtySecondLimit\","
                        + "\"Message\":\"30秒内重复发送\"}]}}");
        ApiException e2 = assertThrows(ApiException.class,
                () -> new TencentSmsProvider(p, http).send(MESSAGE));
        assertEquals(502, e2.getCode());
        assertTrue(e2.getMessage().contains("LimitExceeded"));
    }

    // ---------- 院内 HTTP ----------

    @Test
    void hospitalDefaultBodyHeadersAndSuccessPath() {
        SmsProperties p = props("hospital");
        p.hospitalUrl = "http://10.0.0.8:9000/sms/send";
        p.hospitalHeadersJson = "{\"Authorization\":\"Bearer hospital-token\"}";
        p.hospitalSuccessJsonPath = "data.status";
        p.hospitalSuccessValue = "0";
        p.hospitalMessageIdJsonPath = "data.msgId";
        FakeHttp http = new FakeHttp();
        http.handler = r -> new SmsHttpClient.Response(200,
                "{\"data\":{\"status\":0,\"msgId\":\"h-1\"}}");
        SmsProvider.SmsSendResult result =
                new HospitalSmsProvider(p, http).send(MESSAGE);
        assertEquals("h-1", result.getMessageId());
        SmsHttpClient.Request req = http.requests.get(0);
        assertEquals("Bearer hospital-token", req.getHeaders().get("Authorization"));
        assertTrue(req.getBody().contains("\"phone\":\"" + PHONE + "\""));
        assertTrue(req.getBody().contains("\"code\":\"654321\""));
        assertTrue(req.getBody().contains("\"signName\":\"市第一医院\""));
        assertTrue(req.getBody().contains("\"expireMinutes\":5"));
    }

    @Test
    void hospitalFormTemplateAndFailureJudgement() {
        SmsProperties p = props("hospital");
        p.hospitalUrl = "https://sms.hospital.local/send";
        p.hospitalContentType = "application/x-www-form-urlencoded";
        p.hospitalBodyTemplate = "mobile={{phone}}&content={{code}}&tpl={{templateCode}}";
        p.hospitalSuccessJsonPath = "result[0].code";
        p.hospitalSuccessValue = "SUCCESS";
        p.hospitalMessageJsonPath = "result[0].msg";
        FakeHttp http = new FakeHttp();
        http.handler = r -> new SmsHttpClient.Response(200,
                "{\"result\":[{\"code\":\"FAIL\",\"msg\":\"余额不足\"}]}");
        ApiException e = assertThrows(ApiException.class,
                () -> new HospitalSmsProvider(p, http).send(MESSAGE));
        assertEquals(502, e.getCode());
        assertTrue(e.getMessage().contains("余额不足"));
        assertEquals("mobile=" + PHONE + "&content=654321&tpl=SMS_1001",
                http.requests.get(0).getBody());

        // 未知占位符：501 且不发送，避免模板原文被当短信发出
        p.hospitalBodyTemplate = "{\"x\":\"{{unknown}}\"}";
        int before = http.requests.size();
        ApiException e2 = assertThrows(ApiException.class,
                () -> new HospitalSmsProvider(p, http).send(MESSAGE));
        assertEquals(501, e2.getCode());
        assertEquals(before, http.requests.size());

        // 请求头 JSON 不合法：501
        p.hospitalBodyTemplate = "";
        p.hospitalHeadersJson = "not-json";
        assertEquals(501, assertThrows(ApiException.class,
                () -> new HospitalSmsProvider(p, http).send(MESSAGE)).getCode());
    }

    @Test
    void hospitalHttpOnlySuccessWhenNoPathConfigured() {
        SmsProperties p = props("hospital");
        p.hospitalUrl = "http://10.0.0.8/sms";
        FakeHttp http = new FakeHttp();
        http.handler = r -> new SmsHttpClient.Response(204, "");
        assertNotNull(new HospitalSmsProvider(p, http).send(MESSAGE));
        http.handler = r -> new SmsHttpClient.Response(500, "error");
        assertEquals(502, assertThrows(ApiException.class,
                () -> new HospitalSmsProvider(p, http).send(MESSAGE)).getCode());
    }

    // ---------- 验证码统一层（自有库） ----------

    /** 内存假自有库：模拟 insert/count/find/updateOne/updateMany。 */
    static final class FakeAppDb {
        final List<Document> store = new ArrayList<>();
        final MongoTemplate template = mock(MongoTemplate.class);
        @SuppressWarnings("unchecked")
        final MongoCollection<Document> collection = mock(MongoCollection.class);

        FakeAppDb() {
            when(template.getCollection(SmsVerificationService.COLLECTION))
                    .thenReturn(collection);
            when(collection.insertOne(any(Document.class))).thenAnswer(inv -> {
                store.add(new Document(inv.getArgument(0)));
                return null;
            });
            when(template.count(any(Query.class),
                    eq(SmsVerificationService.COLLECTION)))
                    .thenAnswer(inv -> store.stream()
                            .filter(d -> matches(d,
                                    ((Query) inv.getArgument(0)).getQueryObject()))
                            .count());
            when(template.find(any(Query.class), eq(Document.class),
                    eq(SmsVerificationService.COLLECTION)))
                    .thenAnswer(inv -> {
                        List<Document> out = new ArrayList<>();
                        for (Document d : store) {
                            if (matches(d,
                                    ((Query) inv.getArgument(0)).getQueryObject())) {
                                out.add(new Document(d));
                            }
                        }
                        return out;
                    });
            when(collection.updateOne(any(Document.class), any(Document.class)))
                    .thenAnswer(inv -> apply(inv.getArgument(0),
                            inv.getArgument(1), false));
            when(collection.updateMany(any(Document.class), any(Document.class)))
                    .thenAnswer(inv -> apply(inv.getArgument(0),
                            inv.getArgument(1), true));
        }

        private UpdateResult apply(Document filter, Document update, boolean many) {
            long matched = 0;
            long modified = 0;
            Document set = update.get("$set", Document.class);
            for (Document doc : store) {
                if (!matches(doc, filter)) continue;
                matched++;
                boolean changed = false;
                if (set != null) {
                    for (Map.Entry<String, Object> e : set.entrySet()) {
                        if (!java.util.Objects.equals(doc.get(e.getKey()),
                                e.getValue())) {
                            doc.put(e.getKey(), e.getValue());
                            changed = true;
                        }
                    }
                }
                if (changed) modified++;
                if (!many) break;
            }
            return UpdateResult.acknowledged(matched, modified, null);
        }

        static boolean matches(Document doc, Document filter) {
            for (Map.Entry<String, Object> e : filter.entrySet()) {
                if ("$and".equals(e.getKey())) {
                    for (Object sub : (List<?>) e.getValue()) {
                        if (!matches(doc, (Document) sub)) return false;
                    }
                    continue;
                }
                Object actual = doc.get(e.getKey());
                Object expected = e.getValue();
                if (expected instanceof Document) {
                    for (Map.Entry<String, Object> op
                            : ((Document) expected).entrySet()) {
                        long a = actual instanceof Number
                                ? ((Number) actual).longValue() : Long.MIN_VALUE;
                        long v = op.getValue() instanceof Number
                                ? ((Number) op.getValue()).longValue() : 0L;
                        switch (op.getKey()) {
                            case "$gt": if (!(a > v)) return false; break;
                            case "$gte": if (!(a >= v)) return false; break;
                            case "$lt": if (!(a < v)) return false; break;
                            case "$ne":
                                if (java.util.Objects.equals(actual, op.getValue())) {
                                    return false;
                                }
                                break;
                            default: return false;
                        }
                    }
                } else if (!java.util.Objects.equals(actual, expected)) {
                    return false;
                }
            }
            return true;
        }
    }

    /** 捕获验证码的假 provider（可模拟平台失败）。 */
    static final class FakeProvider implements SmsProvider {
        SmsMessage last;
        int calls;
        boolean fail;

        @Override public String name() { return "hospital"; }
        @Override public boolean configured() { return true; }
        @Override public String missingConfig() { return ""; }

        @Override
        public SmsSendResult send(SmsMessage message) {
            calls++;
            last = message;
            if (fail) throw new ApiException(502, "院内短信平台发送失败（HTTP 500）");
            return new SmsSendResult("hospital", "msg-" + calls, "0");
        }
    }

    private SmsVerificationService service(FakeAppDb db, FakeProvider provider,
                                           SmsProperties p, AtomicLong clock) {
        return new SmsVerificationService(db.template, p,
                List.of(provider), clock::get);
    }

    @Test
    void sendVerifyConsumeLifecycleStoresOnlyHashes() {
        FakeAppDb db = new FakeAppDb();
        FakeProvider provider = new FakeProvider();
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        SmsVerificationService svc = service(db, provider,
                props("hospital"), clock);
        Map<String, Object> out = svc.sendBindCode("V1001", PHONE, "10.0.0.1");
        assertEquals("138****1234", out.get("maskedPhone"));
        assertFalse(out.containsKey("demoCode"));
        String code = provider.last.getCode();
        assertTrue(code.matches("\\d{6}"));
        assertEquals(1, db.store.size());
        Document stored = db.store.get(0);
        assertEquals("pending", stored.getString("status"));
        assertFalse(stored.toString().contains(PHONE));
        assertFalse(stored.toString().contains("\"" + code + "\""));
        assertNotEquals(code, stored.getString("codeHash"));

        // 错误验证码计次、正确验证码校验通过、消费后不可再用
        String wrong = "000000".equals(code) ? "111111" : "000000";
        assertThrows(SecurityException.class,
                () -> svc.verifyBindCode("V1001", PHONE, wrong));
        assertEquals(1, ((Number) db.store.get(0).get("attempts")).intValue());
        SmsVerificationService.Verification v =
                svc.verifyBindCode("V1001", PHONE, code);
        svc.consume(v);
        assertEquals("consumed", db.store.get(0).getString("status"));
        assertThrows(SecurityException.class,
                () -> svc.verifyBindCode("V1001", PHONE, code));
        // 换住院号/手机号校验不通过（验证码绑定发送对象）
        assertThrows(SecurityException.class,
                () -> svc.verifyBindCode("V2002", PHONE, code));
    }

    @Test
    void resendIntervalAndHourlyLimitAre429WithoutExtraSend() {
        FakeAppDb db = new FakeAppDb();
        FakeProvider provider = new FakeProvider();
        SmsProperties p = props("hospital");
        p.maxPerPhonePerHour = 1;
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        SmsVerificationService svc = service(db, provider, p, clock);
        svc.sendBindCode("V1001", PHONE, "10.0.0.1");
        ApiException e = assertThrows(ApiException.class,
                () -> svc.sendBindCode("V1001", PHONE, "10.0.0.1"));
        assertEquals(429, e.getCode());
        clock.addAndGet(61_000L);
        ApiException e2 = assertThrows(ApiException.class,
                () -> svc.sendBindCode("V1001", PHONE, "10.0.0.1"));
        assertEquals(429, e2.getCode());
        assertEquals(1, provider.calls);
    }

    @Test
    void expiredCodeAndAttemptLimitInvalidate() {
        FakeAppDb db = new FakeAppDb();
        FakeProvider provider = new FakeProvider();
        SmsProperties p = props("hospital");
        p.maxVerifyAttempts = 2;
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        SmsVerificationService svc = service(db, provider, p, clock);
        svc.sendBindCode("V1001", PHONE, "10.0.0.1");
        String code = provider.last.getCode();
        String wrong = "000000".equals(code) ? "111111" : "000000";
        assertThrows(SecurityException.class,
                () -> svc.verifyBindCode("V1001", PHONE, wrong));
        SecurityException e = assertThrows(SecurityException.class,
                () -> svc.verifyBindCode("V1001", PHONE, wrong));
        assertTrue(e.getMessage().contains("次数过多"));
        assertEquals("invalidated", db.store.get(0).getString("status"));
        assertThrows(SecurityException.class,
                () -> svc.verifyBindCode("V1001", PHONE, code));

        clock.addAndGet(61_000L);
        svc.sendBindCode("V1001", PHONE, "10.0.0.1");
        String code2 = provider.last.getCode();
        clock.addAndGet(6 * 60_000L);
        SecurityException expired = assertThrows(SecurityException.class,
                () -> svc.verifyBindCode("V1001", PHONE, code2));
        assertTrue(expired.getMessage().contains("已过期"));
    }

    @Test
    void providerFailureMarksFailedAndStillRateLimited() {
        FakeAppDb db = new FakeAppDb();
        FakeProvider provider = new FakeProvider();
        provider.fail = true;
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        SmsVerificationService svc = service(db, provider,
                props("hospital"), clock);
        ApiException e = assertThrows(ApiException.class,
                () -> svc.sendBindCode("V1001", PHONE, "10.0.0.1"));
        assertEquals(502, e.getCode());
        assertEquals("failed", db.store.get(0).getString("status"));
        // 失败也计数：立即重试被重发间隔拦下，不重复调用平台
        assertEquals(429, assertThrows(ApiException.class,
                () -> svc.sendBindCode("V1001", PHONE, "10.0.0.1")).getCode());
        assertEquals(1, provider.calls);
    }

    @Test
    void noneUnknownAndUnconfiguredProviderAre501() {
        FakeAppDb db = new FakeAppDb();
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        SmsVerificationService none = new SmsVerificationService(
                db.template, props("none"), List.of(), clock::get);
        assertFalse(none.hasSelectedProvider());
        assertEquals(501, assertThrows(ApiException.class,
                () -> none.sendBindCode("V1001", PHONE, null)).getCode());

        SmsVerificationService unknown = new SmsVerificationService(
                db.template, props("carrier-pigeon"), List.of(), clock::get);
        assertTrue(unknown.hasSelectedProvider());
        assertEquals(501, assertThrows(ApiException.class,
                () -> unknown.sendBindCode("V1001", PHONE, null)).getCode());

        SmsProperties p = props("aliyun");
        SmsVerificationService unconfigured = new SmsVerificationService(
                db.template, p,
                List.of(new AliyunSmsProvider(p, new FakeHttp())), clock::get);
        assertFalse(unconfigured.configured());
        ApiException e = assertThrows(ApiException.class,
                () -> unconfigured.sendBindCode("V1001", PHONE, null));
        assertEquals(501, e.getCode());
        assertTrue(e.getMessage().contains("SMS_ALIYUN_ACCESS_KEY_ID"));
        assertFalse(unconfigured.publicStatus().toString().contains("secret"));
    }

    // ---------- 绑定集成 ----------

    @SuppressWarnings("unchecked")
    private PatientService patientService(FakeAppDb db, FakeProvider provider,
                                          SmsProperties p, AtomicLong clock,
                                          Document patient) {
        MongoTemplate ordb = mock(MongoTemplate.class);
        Document op = new Document("visitID", "V1001")
                .append("patientID", "P1").append("patient", patient);
        when(ordb.find(any(Query.class), eq(Document.class), eq("operation")))
                .thenReturn(List.of(op));
        MongoTemplate app = mock(MongoTemplate.class);
        MongoCollection<Document> coll = mock(MongoCollection.class);
        when(app.getCollection(anyString())).thenReturn(coll);
        SmsVerificationService sms = service(db, provider, p, clock);
        return new PatientService(ordb, app, mock(ProgressService.class),
                mock(KnowledgeService.class), sms, "999999", true);
    }

    private BindRequest bindReq(String phone, String smsCode) {
        BindRequest req = new BindRequest();
        req.setVisitID("V1001");
        req.setName("张三");
        req.setIdCardLast4("1234");
        req.setPhone(phone);
        req.setSmsCode(smsCode);
        return req;
    }

    @Test
    void bindWithRealSmsCodeConsumesOnlyOnSuccess() {
        FakeAppDb db = new FakeAppDb();
        FakeProvider provider = new FakeProvider();
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        // 无身份证号存量记录：真实短信验证码可作身份兜底，演示码不生效
        PatientService svc = patientService(db, provider, props("hospital"),
                clock, new Document("name", "张三"));
        Map<String, Object> sent = svc.sendSms(bindReq(PHONE, null), "10.0.0.1");
        assertEquals("138****1234", sent.get("maskedPhone"));
        assertFalse(sent.containsKey("demoCode"));
        String code = provider.last.getCode();

        // 身份核对失败不消费验证码，改对后可重试
        BindRequest wrongName = bindReq(PHONE, code);
        wrongName.setName("李四");
        assertThrows(SecurityException.class, () -> svc.bind(wrongName));
        assertEquals("pending", db.store.get(0).getString("status"));

        Map<String, Object> out = svc.bind(bindReq(PHONE, code));
        assertNotNull(out.get("token"));
        assertEquals(true, out.get("smsVerified"));
        assertEquals("consumed", db.store.get(0).getString("status"));

        // 演示码在真实通道下不生效
        assertThrows(SecurityException.class,
                () -> svc.bind(bindReq(PHONE, "999999")));
    }

    @Test
    void sendSmsRequiresIdentityMatchAndCodeRequiredEnforced() {
        FakeAppDb db = new FakeAppDb();
        FakeProvider provider = new FakeProvider();
        SmsProperties p = props("hospital");
        p.codeRequired = true;
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        PatientService svc = patientService(db, provider, p, clock,
                new Document("name", "张三")
                        .append("socialId", "510000199001011234"));
        // 身份证后四位不匹配：不发送（防任意号码刷短信）
        BindRequest wrongId = bindReq(PHONE, null);
        wrongId.setIdCardLast4("9999");
        assertThrows(SecurityException.class,
                () -> svc.sendSms(wrongId, "10.0.0.1"));
        assertEquals(0, provider.calls);
        // 缺手机号 400
        assertThrows(IllegalArgumentException.class,
                () -> svc.sendSms(bindReq(null, null), "10.0.0.1"));
        // code-required=true 时绑定不填验证码 400
        assertThrows(IllegalArgumentException.class,
                () -> svc.bind(bindReq(PHONE, null)));
    }
}
