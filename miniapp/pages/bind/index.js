const api = require('../../utils/api');
const prefs = require('../../utils/prefs');
Page({
  data: { visitID: '', name: '', idCardLast4: '', smsCode: '', sending: false, binding: false, hint: '', fontClass: '' },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); },
  input(e) { this.setData({ [e.currentTarget.dataset.k]: e.detail.value }); },
  async sendSms() {
    if (!this.data.visitID || !this.data.name) { wx.showToast({ title: '请先填住院号和姓名', icon: 'none' }); return; }
    this.setData({ sending: true });
    try {
      const r = await api.sendSms({ visitID: this.data.visitID, name: this.data.name, idCardLast4: this.data.idCardLast4 });
      // 演示环境后端可能返回 demoCode；正式短信通道上线后不再返回
      this.setData({ hint: r && r.demoCode ? '演示验证码：' + r.demoCode : '验证码已发送' });
    } catch (e) { wx.showToast({ title: e.message || '发送失败', icon: 'none' }); }
    this.setData({ sending: false });
  },
  async bind() {
    if (!this.data.visitID || !this.data.name) { wx.showToast({ title: '请填写住院号和姓名', icon: 'none' }); return; }
    this.setData({ binding: true });
    try {
      const r = await api.bind({ visitID: this.data.visitID, name: this.data.name,
        idCardLast4: this.data.idCardLast4, smsCode: this.data.smsCode });
      if (r && r.token) api.setToken(r.token);
      wx.showToast({ title: '绑定成功' });
      wx.switchTab({ url: '/pages/home/index' });
    } catch (e) { wx.showToast({ title: e.message || '绑定失败', icon: 'none' }); }
    this.setData({ binding: false });
  }
});
