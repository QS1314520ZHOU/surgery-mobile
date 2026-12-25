package com.hospital.surgerymobile.security;

import org.bson.Document;

import java.time.Instant;

/**
 * 会话/绑定 token 过期判定（医护 staff_sessions、患者 bindings 共用）。
 *
 * <p>新签发记录写 expiresAt；旧记录无 expiresAt 时按 createdAt + TTL 推算；
 * 两者都缺失或不可解析视为已过期（fail-closed），避免无期限 token。
 * TTL 由 application.yml surgery.session.* 配置，院方确认后调整。
 */
public final class SessionExpiry {

    private SessionExpiry() {
    }

    /** 签发时计算 expiresAt（ISO 字符串，与 createdAt 口径一致）。 */
    public static String expiresAt(Instant issuedAt, long ttlHours) {
        return issuedAt.plusSeconds(Math.max(1, ttlHours) * 3600L).toString();
    }

    public static boolean isExpired(Document session, long ttlHours, Instant now) {
        if (session == null) return true;
        Instant expires = parse(session.getString("expiresAt"));
        if (expires == null) {
            Instant created = parse(session.getString("createdAt"));
            if (created == null) return true;
            expires = created.plusSeconds(Math.max(1, ttlHours) * 3600L);
        }
        return !expires.isAfter(now);
    }

    private static Instant parse(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Instant.parse(value.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
