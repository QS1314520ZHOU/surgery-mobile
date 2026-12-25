package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.service.DingtalkService;
import com.hospital.surgerymobile.service.PlatformNotifyService;
import com.hospital.surgerymobile.service.SmsVerificationService;
import com.hospital.surgerymobile.service.WechatService;
import com.hospital.surgerymobile.service.WecomService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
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
    private final SmsVerificationService sms;

    public PlatformController(WechatService wechat, WecomService wecom,
                              DingtalkService dingtalk,
                              PlatformNotifyService platforms,
                              SmsVerificationService sms) {
        this.wechat = wechat;
        this.wecom = wecom;
        this.dingtalk = dingtalk;
        this.platforms = platforms;
        this.sms = sms;
    }

    /** GET /api/platform/config?app=patient|staff（默认 patient，兼容旧调用）。 */
    @GetMapping("/config")
    public ApiResponse<Map<String, Object>> config(
            @RequestParam(value = "app", required = false) String app) {
        try {
            Map<String, Object> out = wechat.publicConfig(app);
            // 企业微信/钉钉启用状态（不含密钥；corpId/agentId 为公开标识）。
            out.putAll(platforms.publicStatuses());
            // 短信通道状态（provider/是否配置齐全/验证码是否必填，不含密钥）。
            out.put("sms", sms.publicStatus());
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
     * POST /api/platform/wechat/phone {code}（仅患者小程序）
     * getPhoneNumber 一次性 code 换手机号：成功返回
     * {phoneNumber, maskedPhone, phoneVerified:true, phoneTicket, expiresInSeconds}，
     * 绑定时带 phoneTicket 由服务端核销免短信验证码（住院号/身份证后四位仍核对）。
     * 未启用/缺密钥 501、微信 errcode 502、超限流 429，不伪造已验证。
     * 需企业认证主体才有接口权限；H5 无此能力，走原短信/身份证后四位流程。
     */
    @PostMapping("/wechat/phone")
    public ApiResponse<Map<String, Object>> wechatPhone(
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request) {
        try {
            Object raw = body == null ? null : body.get("code");
            if (raw != null && !(raw instanceof String)) {
                return ApiResponse.error(400, "手机号授权 code 不合法");
            }
            String code = raw == null ? null : ((String) raw).trim();
            // 限流键只用远端地址（不采信可伪造的 X-Forwarded-For；
            // 网关后部署时远端为网关地址，全局上限仍兜底）。
            String clientKey = request == null ? null : request.getRemoteAddr();
            return ApiResponse.ok(wechat.getPhoneNumber(code, clientKey));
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
