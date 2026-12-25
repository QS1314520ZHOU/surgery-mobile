package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * 钉钉（医护端）适配：免登 code 换 userid + 工作通知推送。
 *
 * <p>版本说明：取 token 用旧版 oapi gettoken（appkey/appsecret），与免登
 * topapi/v2/user/getuserinfo、工作通知 asyncsend_v2 同属旧版 oapi 体系，
 * access_token 走 query 参数。新版 api.dingtalk.com/v1.0/oauth2/accessToken
 * 配合 x-acs-dingtalk-access-token 头是另一套，未混用；后续迁移新版时
 * 三处一起换，见 docs/PLATFORM_ADAPTERS.md。
 * 配置 platform.dingtalk.*，密钥只走环境变量。</p>
 */
@Service
public class DingtalkService extends AbstractStaffPlatformService {

    public static final String PLATFORM = "dingtalk";

    private static final String GETTOKEN_URL =
            "https://oapi.dingtalk.com/gettoken";
    private static final String GETUSERINFO_URL =
            "https://oapi.dingtalk.com/topapi/v2/user/getuserinfo";
    private static final String ASYNC_SEND_URL =
            "https://oapi.dingtalk.com/topapi/message/corpconversation/asyncsend_v2";

    @Autowired
    public DingtalkService(@Qualifier("appTemplate") MongoTemplate appTemplate, WechatHttpClient http,
                           StaffService staffService,
                           @Value("${platform.dingtalk.enabled:false}") boolean enabled,
                           @Value("${platform.dingtalk.corp-id:}") String corpId,
                           @Value("${platform.dingtalk.app-key:}") String appKey,
                           @Value("${platform.dingtalk.app-secret:}") String appSecret,
                           @Value("${platform.dingtalk.agent-id:}") String agentId) {
        this(appTemplate, http, staffService,
                new Config(enabled, corpId, appKey, appSecret, agentId),
                System::currentTimeMillis);
    }

    /** 单测构造：注入假 HTTP、配置与时钟。 */
    DingtalkService(@Qualifier("appTemplate") MongoTemplate appTemplate, WechatHttpClient http,
                    StaffService staffService, Config config, LongSupplier clock) {
        super(appTemplate, http, staffService, config, clock);
    }

    @Override
    public String platform() {
        return PLATFORM;
    }

    @Override
    protected String displayName() {
        return "钉钉";
    }

    @Override
    protected boolean loginConfigured() {
        // corpId 供前端免登使用，后端换码/推送只需要 AppKey/AppSecret。
        return !config.appKey.isEmpty() && !config.secret.isEmpty();
    }

    @Override
    protected String exchangeCode(String code) {
        String payload;
        try {
            payload = json.writeValueAsString(Map.of("code", code));
        } catch (Exception e) {
            throw new IllegalStateException("请求序列化失败");
        }
        JsonNode node = callPlatform(() -> http.postJson(
                GETUSERINFO_URL + "?access_token=" + enc(accessToken()), payload),
                "免登换取 userid");
        JsonNode result = node.get("result");
        String userid = result == null ? null : text(result, "userid");
        if (userid == null || userid.isBlank()) {
            throw new com.hospital.surgerymobile.model.ApiException(502,
                    "钉钉未返回 userid，请重试");
        }
        return userid;
    }

    @Override
    protected TokenResult fetchToken() {
        String url = GETTOKEN_URL
                + "?appkey=" + enc(config.appKey)
                + "&appsecret=" + enc(config.secret);
        JsonNode node = callPlatform(() -> http.get(url), "获取 access_token");
        long expiresIn = node.hasNonNull("expires_in")
                ? node.get("expires_in").asLong(7200) : 7200;
        return new TokenResult(text(node, "access_token"), expiresIn);
    }

    @Override
    protected SendResult doSend(String accessToken, String externalId,
                                String title, String content, String url) {
        Map<String, Object> msg = new LinkedHashMap<>();
        if (url != null && !url.isBlank()) {
            msg.put("msgtype", "oa");
            Map<String, Object> oa = new LinkedHashMap<>();
            oa.put("message_url", url.trim());
            oa.put("head", Map.of("bgcolor", "FF0F2A44",
                    "text", title == null ? "" : title));
            Map<String, Object> oaBody = new LinkedHashMap<>();
            oaBody.put("title", title == null ? "" : title);
            oaBody.put("content", content == null ? "" : content);
            oa.put("body", oaBody);
            msg.put("oa", oa);
        } else {
            msg.put("msgtype", "text");
            String text = (title == null || title.isBlank() ? "" : title + "\n")
                    + (content == null ? "" : content);
            msg.put("text", Map.of("content", text));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("agent_id", parseAgentId());
        body.put("userid_list", externalId);
        body.put("msg", msg);
        String payload;
        try {
            payload = json.writeValueAsString(body);
        } catch (Exception e) {
            throw new IllegalStateException("消息序列化失败");
        }
        JsonNode node = parse(http.postJson(
                ASYNC_SEND_URL + "?access_token=" + enc(accessToken), payload),
                "发送工作通知");
        int errcode = node.hasNonNull("errcode")
                ? node.get("errcode").asInt(0) : 0;
        return new SendResult(errcode, text(node, "errmsg"));
    }

    @Override
    protected boolean isTokenInvalid(int errcode) {
        // 40014 不合法的 access_token
        return errcode == 40014;
    }

    private long parseAgentId() {
        try {
            return Long.parseLong(config.agentId);
        } catch (NumberFormatException e) {
            throw new IllegalStateException("钉钉 agent-id 须为数字");
        }
    }
}
