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
 * 企业微信（医护端）适配：网页授权 OAuth code 换 userid + 应用消息推送。
 *
 * <p>登录走工作台 H5 网页授权：前端跳企业微信 OAuth 授权页拿 code，
 * 后端 auth/getuserinfo 换 userid（企业成员才有 userid；外部联系人只返回
 * openid，本系统拒绝并说明）。企业微信小程序 code2session 是另一条路，
 * 需小程序 AppID/Secret 与本自建应用参数不同，未实现，见
 * docs/PLATFORM_ADAPTERS.md。配置 platform.wecom.*，密钥只走环境变量。</p>
 */
@Service
public class WecomService extends AbstractStaffPlatformService {

    public static final String PLATFORM = "wecom";

    private static final String GETTOKEN_URL =
            "https://qyapi.weixin.qq.com/cgi-bin/gettoken";
    private static final String GETUSERINFO_URL =
            "https://qyapi.weixin.qq.com/cgi-bin/auth/getuserinfo";
    private static final String MESSAGE_SEND_URL =
            "https://qyapi.weixin.qq.com/cgi-bin/message/send";

    @Autowired
    public WecomService(@Qualifier("appTemplate") MongoTemplate appTemplate, WechatHttpClient http,
                        StaffService staffService,
                        @Value("${platform.wecom.enabled:false}") boolean enabled,
                        @Value("${platform.wecom.corp-id:}") String corpId,
                        @Value("${platform.wecom.agent-id:}") String agentId,
                        @Value("${platform.wecom.secret:}") String secret) {
        this(appTemplate, http, staffService,
                new Config(enabled, corpId, "", secret, agentId),
                System::currentTimeMillis);
    }

    /** 单测构造：注入假 HTTP、配置与时钟。 */
    WecomService(@Qualifier("appTemplate") MongoTemplate appTemplate, WechatHttpClient http,
                 StaffService staffService, Config config, LongSupplier clock) {
        super(appTemplate, http, staffService, config, clock);
    }

    @Override
    public String platform() {
        return PLATFORM;
    }

    @Override
    protected String displayName() {
        return "企业微信";
    }

    @Override
    protected boolean loginConfigured() {
        return !config.corpId.isEmpty() && !config.secret.isEmpty();
    }

    @Override
    protected String exchangeCode(String code) {
        String url = GETUSERINFO_URL
                + "?access_token=" + enc(accessToken())
                + "&code=" + enc(code);
        JsonNode node = callPlatform(() -> http.get(url), "免登换取 userid");
        String userid = text(node, "userid");
        if (userid == null || userid.isBlank()) {
            // 外部联系人只返回 openid：非企业成员不发医护会话。
            throw new com.hospital.surgerymobile.model.ApiException(502,
                    "企业微信未返回 userid（非企业成员或授权范围不足）");
        }
        return userid;
    }

    @Override
    protected TokenResult fetchToken() {
        String url = GETTOKEN_URL
                + "?corpid=" + enc(config.corpId)
                + "&corpsecret=" + enc(config.secret);
        JsonNode node = callPlatform(() -> http.get(url), "获取 access_token");
        long expiresIn = node.hasNonNull("expires_in")
                ? node.get("expires_in").asLong(7200) : 7200;
        return new TokenResult(text(node, "access_token"), expiresIn);
    }

    @Override
    protected SendResult doSend(String accessToken, String externalId,
                                String title, String content, String url) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("touser", externalId);
        body.put("agentid", parseAgentId());
        if (url != null && !url.isBlank()) {
            body.put("msgtype", "textcard");
            Map<String, Object> card = new LinkedHashMap<>();
            card.put("title", title == null ? "" : title);
            card.put("description", content == null ? "" : content);
            card.put("url", url.trim());
            card.put("btntxt", "查看详情");
            body.put("textcard", card);
        } else {
            body.put("msgtype", "text");
            String text = (title == null || title.isBlank() ? "" : title + "\n")
                    + (content == null ? "" : content);
            body.put("text", Map.of("content", text));
        }
        String payload;
        try {
            payload = json.writeValueAsString(body);
        } catch (Exception e) {
            throw new IllegalStateException("消息序列化失败");
        }
        JsonNode node = parse(http.postJson(
                MESSAGE_SEND_URL + "?access_token=" + enc(accessToken), payload),
                "发送应用消息");
        int errcode = node.hasNonNull("errcode")
                ? node.get("errcode").asInt(0) : 0;
        return new SendResult(errcode, text(node, "errmsg"));
    }

    @Override
    protected boolean isTokenInvalid(int errcode) {
        // 40014 access_token 不合法 / 42001 access_token 已过期
        return errcode == 40014 || errcode == 42001;
    }

    private long parseAgentId() {
        try {
            return Long.parseLong(config.agentId);
        } catch (NumberFormatException e) {
            throw new IllegalStateException("企业微信 agent-id 须为数字");
        }
    }
}
