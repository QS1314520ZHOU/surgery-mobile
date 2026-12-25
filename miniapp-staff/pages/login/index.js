const api = require('../../utils/api');
Page({
  data: { loginName: '', password: '', error: '', loading: false, invalid: {} },
  onShow() {
    if (api.getToken()) wx.switchTab({ url: '/pages/dashboard/index' });
  },
  onInput(e) {
    const field = e.currentTarget.dataset.field;
    this.setData({ [field]: e.detail.value, error: '', ['invalid.' + field]: false });
  },
  async submit() {
    if (this.data.loading) return;
    const { loginName, password } = this.data;
    if (!loginName.trim() || !password) {
      this.setData({ error: '请输入工号和密码',
        invalid: { loginName: !loginName.trim(), password: !password } });
      return;
    }
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.login(loginName.trim(), password);
      if (!data || !data.token) throw new Error('登录失败，未返回会话');
      if (!api.setToken(data.token)) throw new Error('登录状态保存失败，请重试');
      api.setUser(data.user || null);
      this.setData({ password: '' }); // 口令不留存
      wx.switchTab({ url: '/pages/dashboard/index' });
    } catch (e) {
      this.setData({ error: e.message || '登录失败，请检查后端服务' });
    } finally { this.setData({ loading: false }); }
  }
});
