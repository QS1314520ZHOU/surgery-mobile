package com.hospital.surgerymobile.model;

/** 病人端绑定请求：住院号 + 姓名 + 身份证后4位 + 手机号/短信验证码。 */
public class BindRequest {
    private String visitID;
    private String name;
    private String idCardLast4;
    /** 接收短信验证码的手机号（真实短信通道必填；不落库全文、不进日志）。 */
    private String phone;
    private String smsCode;
    /** 微信登录未绑定时下发的一次性票据（可选，绑定成功后写 wechat_bindings）。 */
    private String bindTicket;
    /**
     * 微信手机号快速验证成功后下发的一次性票据（可选，仅患者小程序）：
     * 服务端核销后免短信验证码；住院号/姓名/身份证后四位核对不因此免除。
     * 前端自报的手机号/已验证标记一律不采信，只认此票据。
     */
    private String phoneTicket;

    public String getVisitID() { return visitID; }
    public void setVisitID(String visitID) { this.visitID = visitID; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getIdCardLast4() { return idCardLast4; }
    public void setIdCardLast4(String idCardLast4) { this.idCardLast4 = idCardLast4; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getSmsCode() { return smsCode; }
    public void setSmsCode(String smsCode) { this.smsCode = smsCode; }
    public String getBindTicket() { return bindTicket; }
    public void setBindTicket(String bindTicket) { this.bindTicket = bindTicket; }
    public String getPhoneTicket() { return phoneTicket; }
    public void setPhoneTicket(String phoneTicket) { this.phoneTicket = phoneTicket; }

    /** 脱敏 toString：身份证后四位/手机号/验证码/票据不进日志。 */
    @Override
    public String toString() {
        return "BindRequest{visitID=" + visitID + ", name=***"
                + ", idCardLast4=***, phone=***, smsCode=***, bindTicket=***, phoneTicket=***}";
    }
}
