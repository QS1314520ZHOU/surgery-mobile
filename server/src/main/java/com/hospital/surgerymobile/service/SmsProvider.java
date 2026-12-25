package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;

/**
 * 可插拔短信通道：阿里云 / 腾讯云 / 院内 HTTP 三种实现，
 * 由 {@code sms.provider} 选择（见 {@link SmsProperties}）。
 *
 * <p>验证码生成/存储/过期/限流/校验由 {@link SmsVerificationService}
 * 在自有库统一实现，provider 只负责把一条验证码短信发出去：
 * 未配置抛 501、平台拒绝/网络失败抛 502，如实报错不伪造成功。
 * 异常与日志不得带密钥、验证码全文与手机号全文。</p>
 */
public interface SmsProvider {

    /** provider 名：aliyun / tencent / hospital。 */
    String name();

    /** 必填配置是否齐全（不发请求、不校验密钥真伪）。 */
    boolean configured();

    /** 缺失的必填配置项（环境变量名清单，不含值）；齐全返回空串。 */
    String missingConfig();

    /**
     * 发送一条验证码短信。
     *
     * @throws ApiException 501 未配置 / 502 平台拒绝或调用失败
     */
    SmsSendResult send(SmsMessage message);

    /** 待发送的验证码短信（手机号已归一为大陆 11 位）。 */
    final class SmsMessage {
        private final String phone;
        private final String code;
        private final int ttlMinutes;
        private final String purpose;

        public SmsMessage(String phone, String code, int ttlMinutes, String purpose) {
            this.phone = phone;
            this.code = code;
            this.ttlMinutes = ttlMinutes;
            this.purpose = purpose;
        }

        public String getPhone() { return phone; }
        public String getCode() { return code; }
        public int getTtlMinutes() { return ttlMinutes; }
        public String getPurpose() { return purpose; }

        /** 脱敏 toString：手机号/验证码不进日志。 */
        @Override
        public String toString() {
            return "SmsMessage{phone=***, code=***, ttlMinutes=" + ttlMinutes
                    + ", purpose=" + purpose + "}";
        }
    }

    /** 平台受理结果（messageId 为平台回执号，用于对账，可空）。 */
    final class SmsSendResult {
        private final String provider;
        private final String messageId;
        private final String providerCode;

        public SmsSendResult(String provider, String messageId, String providerCode) {
            this.provider = provider;
            this.messageId = messageId;
            this.providerCode = providerCode;
        }

        public String getProvider() { return provider; }
        public String getMessageId() { return messageId; }
        public String getProviderCode() { return providerCode; }
    }
}
