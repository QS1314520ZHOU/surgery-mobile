package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.ApiResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 平台适配骨架（第四阶段）：微信小程序配置与登录占位。
 * 未配置 AppID/AppSecret 前不调用微信接口、不伪造 openid；
 * 密钥仅经环境变量注入，禁止写入仓库。接入步骤见 docs/MINIPROGRAM.md。
 */
@RestController
@RequestMapping("/api/platform")
public class PlatformController {

    private final boolean miniEnabled;
    private final String appId;
    private final String appSecret;
    private final String subscribeTemplates;

    public PlatformController(
            @Value("${app.wechat.mini-enabled:false}") boolean miniEnabled,
            @Value("${app.wechat.app-id:}") String appId,
            @Value("${app.wechat.app-secret:}") String appSecret,
            @Value("${app.wechat.subscribe-templates:}") String subscribeTemplates) {
        this.miniEnabled = miniEnabled;
        this.appId = appId;
        this.appSecret = appSecret;
        this.subscribeTemplates = subscribeTemplates;
    }

    @GetMapping("/config")
    public ApiResponse<Map<String, Object>> config() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("wechatMiniEnabled", miniEnabled && configured());
        out.put("subscribeTemplates", templateList());
        out.put("note", miniEnabled && configured()
                ? "小程序登录换取 openid 尚未接入，见 docs/MINIPROGRAM.md"
                : "待院方提供小程序 AppID/AppSecret 与订阅消息模板后启用");
        return ApiResponse.ok(out);
    }

    @PostMapping("/wechat/login")
    public ApiResponse<Map<String, Object>> wechatLogin(
            @RequestBody(required = false) Map<String, Object> body) {
        try {
            String code = body == null || body.get("code") == null
                    ? null : String.valueOf(body.get("code")).trim();
            if (code == null || code.isEmpty()) {
                throw new IllegalArgumentException("缺少 wx.login code");
            }
            if (!miniEnabled) {
                throw new ApiException(501,
                        "小程序登录未配置：待院方提供小程序 AppID/AppSecret 后启用");
            }
            if (!configured()) {
                throw new ApiException(501,
                        "小程序登录未配置：缺少 AppID/AppSecret 环境变量");
            }
            // 已配置密钥但换取 openid 尚未实现：明确报错，不调用微信接口、不伪造 openid。
            throw new ApiException(501,
                    "小程序登录换取 openid 尚未接入，见 docs/MINIPROGRAM.md");
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    private boolean configured() {
        return appId != null && !appId.isBlank()
                && appSecret != null && !appSecret.isBlank();
    }

    private List<String> templateList() {
        List<String> list = new ArrayList<>();
        if (subscribeTemplates != null) {
            for (String t : subscribeTemplates.split(",")) {
                if (!t.isBlank()) list.add(t.trim());
            }
        }
        return list;
    }
}
