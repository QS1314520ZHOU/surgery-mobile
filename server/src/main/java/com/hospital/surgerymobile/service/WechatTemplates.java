package com.hospital.surgerymobile.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 订阅消息模板字段映射集中处。
 *
 * <p>模板 ID 走环境变量（见 application.yml platform.wechat.*.template-*），
 * 但模板的字段名（thing1/time2 等）由院方在微信公众平台选用的模板决定，
 * <b>联调时必须按院方实际模板逐项核对本类字段名与长度限制后调整</b>，
 * 未核对前发送可能被微信以 errcode 47003（模板参数不准确）拒绝，
 * 失败会如实记入 wechat_send_logs，不会伪装成功。</p>
 *
 * <p>data 值不放诊断/住院号等敏感信息，只放通用提醒文案与时间。</p>
 */
final class WechatTemplates {

    private WechatTemplates() {
    }

    static final String KEY_CONSULT_REPLY = "consultReply";
    static final String KEY_SCHEDULE_CHANGE = "scheduleChange";
    static final String KEY_FOLLOWUP = "followup";

    private static final DateTimeFormatter FMT = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"));

    /** 留言回复提醒：thing1=提醒内容，time2=回复时间。待院方模板核对。 */
    static Map<String, String> consultReplyData(Instant repliedAt) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("thing1", "您的咨询留言已回复");
        data.put("time2", FMT.format(repliedAt == null ? Instant.now() : repliedAt));
        return data;
    }

    /** 排班变更提醒：thing1=提醒内容，time2=计划时间。待院方模板核对。 */
    static Map<String, String> scheduleChangeData(String planTimeText) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("thing1", "手术安排有变更，请确认");
        data.put("time2", truncate(planTimeText, 20));
        return data;
    }

    /** 随访提醒：thing1=提醒内容，time2=截止时间。待院方模板核对。 */
    static Map<String, String> followupData(String dueText) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("thing1", "术后随访问卷待填写");
        data.put("time2", truncate(dueText, 20));
        return data;
    }

    private static String truncate(String s, int max) {
        if (s == null || s.isBlank()) return FMT.format(Instant.now());
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }
}
