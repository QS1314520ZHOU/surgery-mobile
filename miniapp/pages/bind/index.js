const api = require('../../utils/api');
const prefs = require('../../utils/prefs');
const wechat = require('../../utils/wechat');
Page({
  data: { visitID: '', name: '', idCardLast4: '', smsCode: '', sending: false, binding: false, hint: '', fontClass: '',
    formError: '', errVisitID: false, errName: false, errIdCard: false, errSms: false, errPhone: false, countdown: 0, smsPhone: '',
    // 微信手机号快速验证：全文只留页面内存不落本地存储，界面显脱敏号；
    // 绑定只带一次性 phoneTicket，服务端核销才算已验证。
    phoneNumber: '', maskedPhone: '', phoneTicket: '', phoneVerified: false,
    phoneLoading: false, phoneError: '' },
  onLoad() { this.tryWechat(); },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); },
  // 已微信绑定的患者免住院号绑定直接进首页；未绑定则存 bindTicket，
  // 随本次住院号绑定一并提交。微信未开通时静默走原绑定表单。
  async tryWechat() {
    if (api.getToken() || this._wxTried) return;
    this._wxTried = true;
    const r = await wechat.tryWechatLogin();
    if (r && r.token) {
      prefs.clearPatientLocal();
      if (api.setToken(r.token)) wx.switchTab({ url: '/pages/home/index' });
    }
  },
  onUnload() { this.stopCountdown(); },
  stopCountdown() { if (this._cdTimer) { clearInterval(this._cdTimer); this._cdTimer = null; } },
  // 发送成功后 60 秒倒计时，期间不可重复发送
  startCountdown(seconds) {
    this.stopCountdown();
    this.setData({ countdown: Number(seconds) > 0 ? Number(seconds) : 60 });
    this._cdTimer = setInterval(() => {
      const n = this.data.countdown - 1;
      if (n <= 0) { this.stopCountdown(); this.setData({ countdown: 0 }); }
      else this.setData({ countdown: n });
    }, 1000);
  },
  input(e) { const k = e.currentTarget.dataset.k;
    const patch = { [k]: e.detail.value, formError: '' };
    if (k === 'visitID') patch.errVisitID = false;
    if (k === 'name') patch.errName = false;
    if (k === 'idCardLast4') patch.errIdCard = false;
    if (k === 'smsCode') patch.errSms = false;
    if (k === 'smsPhone') patch.errPhone = false;
    this.setData(patch); },
  // 微信手机号快速验证：用户授权后拿一次性 code 换手机号+票据。
  // 未开通（501）/未企业认证/用户拒绝/换取失败：如实提示，短信表单保持可用。
  async onGetPhoneNumber(e) {
    if (this.data.phoneLoading || this.data.binding) return;
    const detail = (e && e.detail) || {};
    if (!detail.code) {
      const denied = /deny|cancel/i.test(detail.errMsg || '');
      const msg = denied ? '已取消手机号授权，可填写短信验证码'
        : '微信手机号暂不可用，请改用短信验证码';
      this.setData({ phoneError: msg });
      wx.showToast({ title: msg, icon: 'none', duration: 2500 });
      return;
    }
    this.setData({ phoneLoading: true, phoneError: '' });
    try {
      const r = await api.wechatPhone(detail.code);
      if (!r || !r.phoneTicket || !r.maskedPhone) {
        throw new Error('手机号验证未完成，请改用短信验证码');
      }
      this._phoneTicketExpiresAt = Date.now()
        + (Number(r.expiresInSeconds) || 600) * 1000;
      this.setData({ phoneNumber: r.phoneNumber || '', smsPhone: r.phoneNumber || this.data.smsPhone, maskedPhone: r.maskedPhone,
        phoneTicket: r.phoneTicket, phoneVerified: true,
        smsCode: '', errSms: false, hint: '' });
      this.stopCountdown();
      this.setData({ countdown: 0 });
      wx.showToast({ title: '手机号已验证' });
    } catch (err) {
      const msg = (err && err.message) || '手机号验证失败';
      this.setData({ phoneError: msg + '，可改用短信验证码' });
      wx.showToast({ title: msg, icon: 'none', duration: 2500 });
    }
    this.setData({ phoneLoading: false });
  },
  // 改用短信：清已验证状态（票据弃用、到期自动失效），短信表单恢复。
  clearPhone() {
    if (this.data.binding) return;
    this._phoneTicketExpiresAt = 0;
    this.setData({ phoneNumber: '', maskedPhone: '', phoneTicket: '',
      phoneVerified: false, phoneError: '' });
  },
  // forSms=true 时校验住院号+姓名+身份证后四位+手机号：
  // 真实短信通道发送前后端核对住院记录，防任意号码刷短信。
  validate(forSms) {
    const visitID = (this.data.visitID || '').trim();
    const name = (this.data.name || '').trim();
    const id4 = (this.data.idCardLast4 || '').trim();
    if (!visitID || !name) {
      this.setData({ errVisitID: !visitID, errName: !name,
        formError: '请填写住院号和姓名' });
      wx.showToast({ title: '请填写住院号和姓名', icon: 'none', duration: 2500 });
      return null;
    }
    if (forSms) {
      if (!/^[0-9]{3}[0-9Xx]$/.test(id4)) {
        this.setData({ errIdCard: true, formError: '请输入身份证后四位（末位可为 X）' });
        wx.showToast({ title: '请输入身份证后四位', icon: 'none', duration: 2500 });
        return null;
      }
      const phone = (this.data.smsPhone || '').trim();
      if (!/^1[3-9]\d{9}$/.test(phone)) {
        this.setData({ errPhone: true, formError: '请输入正确的手机号' });
        wx.showToast({ title: '请输入正确的手机号', icon: 'none', duration: 2500 });
        return null;
      }
      this.setData({ errVisitID: false, errName: false, errIdCard: false, errPhone: false, formError: '' });
      return { visitID, name, idCardLast4: id4, phone };
    }
    if (!/^[0-9]{3}[0-9Xx]$/.test(id4)) {
      this.setData({ errIdCard: true, formError: '请输入身份证后四位（末位可为 X）' });
      wx.showToast({ title: '请输入身份证后四位', icon: 'none', duration: 2500 });
      return null;
    }
    this.setData({ errVisitID: false, errName: false, errIdCard: false, formError: '' });
    return { visitID, name, idCardLast4: id4 };
  },
  async sendSms() {
    if (this.data.phoneVerified) return;
    if (this.data.sending || this.data.binding || this.data.countdown > 0) return;
    const v = this.validate(true); if (!v) return;
    this.setData({ sending: true });
    try {
      const r = await api.sendSms(v);
      // 演示环境后端可能返回 demoCode；正式短信通道上线后不再返回
      this.setData({ hint: r && r.demoCode ? '演示验证码：' + r.demoCode
        : '验证码已发送' + (r && r.maskedPhone ? '至 ' + r.maskedPhone : '') });
      this.startCountdown(r && r.resendAfterSeconds);
    } catch (e) { wx.showToast({ title: e.message || '发送失败', icon: 'none', duration: 2500 }); }
    this.setData({ sending: false });
  },
  async bind() {
    if (this.data.binding || this.data.sending) return;
    const v = this.validate(); if (!v) return;
    // 微信手机号已验证则免短信验证码（票据过期清态回退短信表单）；
    // 未验证时验证码必填现状不改（可空、由后端判定）；填了则必须 6 位数字
    if (this.data.phoneVerified
        && this._phoneTicketExpiresAt && Date.now() > this._phoneTicketExpiresAt) {
      this.clearPhone();
      this.setData({ phoneError: '手机号验证已过期，请重新验证或填写短信验证码' });
      wx.showToast({ title: '手机号验证已过期，请重新验证', icon: 'none', duration: 2500 });
      return;
    }
    const sms = this.data.phoneVerified ? '' : (this.data.smsCode || '').trim();
    const smsPhone = (this.data.smsPhone || '').trim();
    if (sms && !/^1[3-9]\d{9}$/.test(smsPhone)) {
      this.setData({ errPhone: true, formError: '请输入接收验证码的手机号' });
      wx.showToast({ title: '请输入接收验证码的手机号', icon: 'none', duration: 2500 });
      return;
    }
    if (sms && !/^\d{6}$/.test(sms)) {
      this.setData({ errSms: true, formError: '短信验证码应为 6 位数字' });
      wx.showToast({ title: '短信验证码应为 6 位数字', icon: 'none', duration: 2500 });
      return;
    }
    this.setData({ binding: true });
    try {
      const bindTicket = wechat.pendingBindTicket();
      const r = await api.bind(Object.assign({}, v,
        { smsCode: sms, phone: sms ? smsPhone : undefined },
        bindTicket ? { bindTicket } : {},
        this.data.phoneVerified && this.data.phoneTicket
          ? { phoneTicket: this.data.phoneTicket } : {}));
      if (!r || !r.token) throw new Error('绑定未完成，请重试');
      // 新会话开始前清掉本机上一位患者数据（草稿/备忘/所选手术）。
      prefs.clearPatientLocal();
      if (!api.setToken(r.token)) throw new Error('绑定信息保存失败，请重试');
      wx.showToast({ title: '绑定成功' });
      wx.switchTab({ url: '/pages/home/index' });
    } catch (e) {
      // 票据已失效/已用/过期：清已验证状态，短信表单恢复供回退
      if (this.data.phoneVerified && /手机号验证/.test((e && e.message) || '')) {
        this.clearPhone();
        this.setData({ phoneError: e.message });
      }
      wx.showToast({ title: e.message || '绑定失败', icon: 'none', duration: 2500 });
    }
    this.setData({ binding: false });
  }
});
