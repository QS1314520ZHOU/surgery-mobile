package com.hospital.surgerymobile.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 手麻系统口令复用：account.pwd 为 MD5 十六进制大写（32 位）。
 * 例：MD5("123456") = E10ADC3949BA59ABBE56E057F20F883E（库内 344 个账号）。
 */
public final class HandAnesPassword {

    private HandAnesPassword() {
    }

    public static String md5UpperHex(String raw) {
        if (raw == null) return null;
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.toUpperCase(Character.forDigit((b >> 4) & 0xF, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(b & 0xF, 16)));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 not available", e);
        }
    }

    /** 存量库均为大写 hex；比较时不区分大小写更稳妥。 */
    public static boolean matches(String rawPassword, String storedPwd) {
        if (rawPassword == null || storedPwd == null || storedPwd.isBlank()) {
            return false;
        }
        String candidate = md5UpperHex(rawPassword);
        if (candidate == null) return false;
        return candidate.equalsIgnoreCase(storedPwd.trim());
    }
}
