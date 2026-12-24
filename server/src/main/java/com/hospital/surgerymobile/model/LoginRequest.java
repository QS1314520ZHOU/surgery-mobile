package com.hospital.surgerymobile.model;

/** 医护端登录请求。 */
public class LoginRequest {
    private String loginName;
    private String password;
    /** 微信登录未绑定时下发的一次性票据（可选，登录成功后写 wechat_bindings）。 */
    private String bindTicket;

    public String getLoginName() { return loginName; }
    public void setLoginName(String loginName) { this.loginName = loginName; }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
    public String getBindTicket() { return bindTicket; }
    public void setBindTicket(String bindTicket) { this.bindTicket = bindTicket; }
}
