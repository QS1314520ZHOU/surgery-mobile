package com.hospital.surgerymobile.security;

import java.util.regex.Pattern;

/**
 * 日志/异常信息脱敏：token、secret、密码、手机号、身份证号不进日志。
 *
 * <p>后端没有逐条业务日志，主要外泄面是未捕获异常（Mongo 重复键错误会带文档值、
 * Jackson 解析错误会带请求体片段、上游 errmsg 可能回显参数）与发送/审计落库字段。
 * 所有进入日志或落库日志表的自由文本先过这里；业务标识（operId/visitID/staffId）
 * 不在此列，审计仍可追溯。</p>
 */
public final class LogSanitizer {

    private static final String MASK = "***";

    /** URL/连接串中的凭据：mongodb://user:pass@、https://user:pass@。 */
    private static final Pattern URL_CREDENTIALS = Pattern.compile(
            "(?i)([a-z][a-z0-9+.-]*://)[^/@\\s:]+:[^/@\\s]+@");

    /** key=value / key: value / "key":"value" 形式的敏感字段。 */
    private static final Pattern KEY_VALUE = Pattern.compile(
            "(?i)\"?(access[_-]?token|refresh[_-]?token|share[_-]?token|bind[_-]?ticket"
                    + "|session[_-]?key|app[_-]?secret|corp[_-]?secret|client[_-]?secret"
                    + "|api[_-]?key|secret|token|password|passwd|pwd|authorization"
                    + "|js[_-]?code|sms[_-]?code|id[_-]?card|social[_-]?id|openid"
                    + "|external[_-]?id|phone|mobile|tel|patient[_-]?name|true[_-]?name"
                    + "|staff[_-]?name|name)\"?\\s*[:=]\\s*\"?[^\",\\s&}\\]]+\"?");

    private static final Pattern BEARER = Pattern.compile(
            "(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+");

    /** 中国大陆手机号（前后不能是数字，避免误伤长数字串中的片段由身份证规则先处理）。 */
    private static final Pattern MOBILE = Pattern.compile(
            "(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    /** 18 位身份证（末位可为 X）与 15 位旧身份证。 */
    private static final Pattern ID_CARD_18 = Pattern.compile(
            "(?<!\\d)\\d{17}[\\dXx](?!\\d)");
    private static final Pattern ID_CARD_15 = Pattern.compile(
            "(?<!\\d)\\d{15}(?!\\d)");

    private LogSanitizer() {
    }

    /** 脱敏自由文本；null 返回 null。超长文本截断，避免整段请求体进日志。 */
    public static String sanitize(String text) {
        if (text == null) return null;
        String out = URL_CREDENTIALS.matcher(text).replaceAll("$1" + MASK + "@");
        out = KEY_VALUE.matcher(out).replaceAll("$1=" + MASK);
        out = BEARER.matcher(out).replaceAll("Bearer " + MASK);
        out = ID_CARD_18.matcher(out).replaceAll(MASK);
        out = MOBILE.matcher(out).replaceAll(MASK);
        out = ID_CARD_15.matcher(out).replaceAll(MASK);
        return out.length() > 500 ? out.substring(0, 500) + "…" : out;
    }

    /** 脱敏任意对象（发送日志 errmsg/reason 等可能是非字符串）。 */
    public static Object sanitizeValue(Object value) {
        return value instanceof String ? sanitize((String) value) : value;
    }
}
