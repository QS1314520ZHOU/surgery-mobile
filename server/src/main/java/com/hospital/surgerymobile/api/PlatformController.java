package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.service.DingtalkService;
import com.hospital.surgerymobile.service.PlatformNotifyService;
import com.hospital.surgerymobile.service.WechatService;
import com.hospital.surgerymobile.service.WecomService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 平台接口：微信小程序配置与登录（患者/医护双端）、企业微信/钉钉医护免登，
 * 配置走环境变量。未配置参数时如实报 501，不调用平台接口、不伪造身份。
 * 接入与联调步骤见 docs/MINIPROGRAM.md 与 docs/PLATFORM_ADAPTERS.md。
 */
@RestController
@RequestMapping("/api/platform")
public class PlatformController {

    private final WechatService wechat;
    private final WecomService wecom;
    private final DingtalkService dingtalk;
    private final PlatformNotifyService platforms;

    public PlatformController(WechatService wechat, WecomService wecom,
                              DingtalkService dingtalk,
                              PlatformNotifyService platforms) {
        this.wechat = wechat;
        this.wecom = wecom;
        this.dingtalk = dingtalk;
        this.platforms = platforms;
    }

    /** GET /api/platform/config?app=patient|staff（默认 patient，兼容旧调用）。 */
    @GetMapping("/config")
    public ApiResponse<Map<String, Object>> config(
            @RequestParam(value = "app", required = false) String app) {
        try {
            Map<String, Object> out = wechat.publicConfig(app);
            // 企业微信/钉钉启用状态（不含密钥；corpId/agentId 为公开标识）。
            out.putAll(platforms.publicStatuses());
            return ApiResponse.ok(out);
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

    /**
     * POST /api/platform/wecom/login {code}
     * 企业微信网页授权 code 换 userid：已绑定返回医护会话；
     * 未绑定返回 {needBind:true, bindTicket, expiresInSeconds}，
     * 前端走医护 /login 并带 bindTicket 完成绑定。
     */
    @PostMapping("/wecom/login")
    public ApiResponse<Map<String, Object>> wecomLogin(
            @RequestBody(required = false) Map<String, Object> body) {
        return platformLogin(body, true);
    }

    /** POST /api/platform/dingtalk/login {code}：钉钉免登，语义同企业微信。 */
    @PostMapping("/dingtalk/login")
    public ApiResponse<Map<String, Object>> dingtalkLogin(
            @RequestBody(required = false) Map<String, Object> body) {
        return platformLogin(body, false);
    }

    private ApiResponse<Map<String, Object>> platformLogin(
            Map<String, Object> body, boolean isWecom) {
        try {
            String code = body == null || body.get("code") == null
                    ? null : String.valueOf(body.get("code")).trim();
            return ApiResponse.ok(isWecom
                    ? wecom.login(code) : dingtalk.login(code));
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }
}
