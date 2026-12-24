package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 医护端平台门面：企业微信 / 钉钉统一入口。
 *
 * <p>notifyStaff(platform, ...) 指定平台推送；notifyStaffAny(...) 对已启用
 * 平台逐个尝试（各自判断绑定，未绑定 skipped）。推送失败不抛异常，
 * 不影响调用方主流程。绑定票据 tryCompleteBind 逐平台尝试，票据不属于
 * 任一平台返回 null（交由微信绑定逻辑继续）。</p>
 */
@Service
public class PlatformNotifyService {

    private final WecomService wecom;
    private final DingtalkService dingtalk;
    private final String notifyBaseUrl;

    @Autowired
    public PlatformNotifyService(WecomService wecom, DingtalkService dingtalk,
                                 @Value("${platform.notify-base-url:}")
                                 String notifyBaseUrl) {
        this.wecom = wecom;
        this.dingtalk = dingtalk;
        this.notifyBaseUrl = notifyBaseUrl == null ? "" : notifyBaseUrl.trim();
    }

    /** 单测构造。 */
    PlatformNotifyService(WecomService wecom, DingtalkService dingtalk,
                          String notifyBaseUrl, boolean testOnly) {
        this.wecom = wecom;
        this.dingtalk = dingtalk;
        this.notifyBaseUrl = notifyBaseUrl == null ? "" : notifyBaseUrl.trim();
    }

    public AbstractStaffPlatformService service(String platform) {
        if (WecomService.PLATFORM.equals(platform)) return wecom;
        if (DingtalkService.PLATFORM.equals(platform)) return dingtalk;
        throw new IllegalArgumentException("platform 仅支持 wecom/dingtalk");
    }

    /** platform/config 附加的双平台状态（不含密钥）。 */
    public Map<String, Object> publicStatuses() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(WecomService.PLATFORM, wecom.publicStatus());
        out.put(DingtalkService.PLATFORM, dingtalk.publicStatus());
        return out;
    }

    /** 逐平台尝试完成绑定；票据不属于任一平台返回 null。 */
    public Map<String, Object> tryCompleteBind(String ticket, String staffId) {
        Map<String, Object> bound = wecom.tryCompleteBind(ticket, staffId);
        if (bound != null) return bound;
        return dingtalk.tryCompleteBind(ticket, staffId);
    }

    /** 指定平台推送：配置齐全且已绑定才发，失败记日志不抛异常。 */
    public Map<String, Object> notifyStaff(String platform, String staffId,
                                           String title, String content,
                                           String url) {
        return service(platform).notifyStaff(staffId, title, content, url);
    }

    /** 任一平台推送：双平台各自判断启用/绑定，结果按平台返回。 */
    public Map<String, Object> notifyStaffAny(String staffId, String title,
                                              String content, String url) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(WecomService.PLATFORM,
                safeNotify(wecom, staffId, title, content, url));
        out.put(DingtalkService.PLATFORM,
                safeNotify(dingtalk, staffId, title, content, url));
        return out;
    }

    private Map<String, Object> safeNotify(AbstractStaffPlatformService svc,
                                           String staffId, String title,
                                           String content, String url) {
        try {
            return svc.notifyStaff(staffId, title, content, url);
        } catch (Exception e) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("platform", svc.platform());
            out.put("sent", false);
            out.put("reason", "推送异常，不影响主流程");
            return out;
        }
    }

    /** 推送跳转链接：配置了 notify-base-url 才拼，否则返回 null 发纯文本。 */
    public String detailUrl(String path) {
        if (notifyBaseUrl.isEmpty() || path == null || path.isBlank()) {
            return null;
        }
        String base = notifyBaseUrl.endsWith("/")
                ? notifyBaseUrl.substring(0, notifyBaseUrl.length() - 1)
                : notifyBaseUrl;
        return base + (path.startsWith("/") ? path : "/" + path);
    }
}
