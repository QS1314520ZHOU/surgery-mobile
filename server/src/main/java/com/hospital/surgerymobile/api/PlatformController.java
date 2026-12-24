package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.service.WechatService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 平台接口：微信小程序配置与登录（患者/医护双端，配置走环境变量）。
 * 未配置 AppID/AppSecret 时如实报 501，不调用微信接口、不伪造 openid。
 * 接入与联调步骤见 docs/MINIPROGRAM.md。
 */
@RestController
@RequestMapping("/api/platform")
public class PlatformController {

    private final WechatService wechat;

    public PlatformController(WechatService wechat) {
        this.wechat = wechat;
    }

    /** GET /api/platform/config?app=patient|staff（默认 patient，兼容旧调用）。 */
    @GetMapping("/config")
    public ApiResponse<Map<String, Object>> config(
            @RequestParam(value = "app", required = false) String app) {
        try {
            return ApiResponse.ok(wechat.publicConfig(app));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    /**
     * POST /api/platform/wechat/login {code, app:'patient'|'staff'}
     * 已绑定返回 {needBind:false, token, profile|user}；
     * 未绑定返回 {needBind:true, bindTicket, expiresInSeconds}，
     * 前端走原绑定/登录接口并带 bindTicket 完成微信绑定。
     */
    @PostMapping("/wechat/login")
    public ApiResponse<Map<String, Object>> wechatLogin(
            @RequestBody(required = false) Map<String, Object> body) {
        try {
            String code = body == null || body.get("code") == null
                    ? null : String.valueOf(body.get("code")).trim();
            String app = body == null || body.get("app") == null
                    ? null : String.valueOf(body.get("app")).trim();
            return ApiResponse.ok(wechat.login(app, code));
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }
}
