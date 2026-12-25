package com.hospital.surgerymobile.model;

/** 病人端绑定请求：住院号 + 姓名 + 身份证后4位（本地演示可省略验证码）。 */
public class BindRequest {
    private String visitID;
    private String name;
    private String idCardLast4;
    private String smsCode;
    /** 微信登录未绑定时下发的一次性票据（可选，绑定成功后写 wechat_bindings）。 */
    private String bindTicket;

    public String getVisitID() { return visitID; }
    public void setVisitID(String visitID) { this.visitID = visitID; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getIdCardLast4() { return idCardLast4; }
    public void setIdCardLast4(String idCardLast4) { this.idCardLast4 = idCardLast4; }
    public String getSmsCode() { return smsCode; }
    public void setSmsCode(String smsCode) { this.smsCode = smsCode; }
    public String getBindTicket() { return bindTicket; }
    public void setBindTicket(String bindTicket) { this.bindTicket = bindTicket; }

    /** 脱敏 toString：身份证后四位/验证码/票据不进日志。 */
    @Override
    public String toString() {
        return "BindRequest{visitID=" + visitID + ", name=***"
                + ", idCardLast4=***, smsCode=***, bindTicket=***}";
    }
}
