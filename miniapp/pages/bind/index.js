const api = require('../../utils/api');
const prefs = require('../../utils/prefs');
Page({
  data: { visitID: '', name: '', idCardLast4: '', smsCode: '', sending: false, binding: false, hint: '', fontClass: '',
    formError: '', errVisitID: false, errName: false, errIdCard: false, errSms: false, countdown: 0 },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); },
  onUnload() { this.stopCountdown(); },
  stopCountdown() { if (this._cdTimer) { clearInterval(this._cdTimer); this._cdTimer = null; } },
  // 发送成功后 60 秒倒计时，期间不可重复发送
  startCountdown() {
    this.stopCountdown();
    this.setData({ countdown: 60 });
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
    this.setData(patch); },
  validate() {
    const visitID = (this.data.visitID || '').trim();
    const name = (this.data.name || '').trim();
    const id4 = (this.data.idCardLast4 || '').trim();
    if (!visitID || !name) {
      this.setData({ errVisitID: !visitID, errName: !name,
        formError: '请填写住院号和姓名' });
      wx.showToast({ title: '请填写住院号和姓名', icon: 'none', duration: 2500 });
      return null;
    }
    if (id4 && !/^[0-9]{3}[0-9Xx]$/.test(id4)) {
      this.setData({ errIdCard: true, formError: '身份证后四位应为 4 位（末位可为 X）' });
      wx.showToast({ title: '身份证后四位格式不对', icon: 'none', duration: 2500 });
      return null;
    }
    this.setData({ errVisitID: false, errName: false, errIdCard: false, formError: '' });
    return { visitID, name, idCardLast4: id4 };
  },
  async sendSms() {
    if (this.data.sending || this.data.binding || this.data.countdown > 0) return;
    const v = this.validate(); if (!v) return;
    this.setData({ sending: true });
    try {
      const r = await api.sendSms(v);
      // 演示环境后端可能返回 demoCode；正式短信通道上线后不再返回
      this.setData({ hint: r && r.demoCode ? '演示验证码：' + r.demoCode : '验证码已发送' });
      this.startCountdown();
    } catch (e) { wx.showToast({ title: e.message || '发送失败', icon: 'none', duration: 2500 }); }
    this.setData({ sending: false });
  },
  async bind() {
    if (this.data.binding || this.data.sending) return;
    const v = this.validate(); if (!v) return;
    // 验证码必填现状不改（可空、由后端判定）；填了则必须 6 位数字
    const sms = (this.data.smsCode || '').trim();
    if (sms && !/^\d{6}$/.test(sms)) {
      this.setData({ errSms: true, formError: '短信验证码应为 6 位数字' });
      wx.showToast({ title: '短信验证码应为 6 位数字', icon: 'none', duration: 2500 });
      return;
    }
    this.setData({ binding: true });
    try {
      const r = await api.bind(Object.assign({}, v,
        { smsCode: (this.data.smsCode || '').trim() }));
      if (r && r.token && !api.setToken(r.token)) throw new Error('绑定信息保存失败，请重试');
      wx.showToast({ title: '绑定成功' });
      wx.switchTab({ url: '/pages/home/index' });
    } catch (e) { wx.showToast({ title: e.message || '绑定失败', icon: 'none', duration: 2500 }); }
    this.setData({ binding: false });
  }
});
