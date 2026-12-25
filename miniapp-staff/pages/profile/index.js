const api = require('../../utils/api');
Page({
  data: { user: null, loading: true, error: '' },
  onShow() { this.load(); },
  onPullDownRefresh() { this.load(); wx.stopPullDownRefresh(); },
  load() {
    this.setData({ loading: true, error: '' });
    if (!api.ensureLogin()) { this.setData({ loading: false, error: '登录状态已失效，请重新登录。' }); return; }
    const user = api.getUser();
    if (!user) { this.setData({ loading: false, user: null, error: '未读取到登录信息，请重新登录。' }); return; }
    this.setData({ loading: false, user });
  },
  relogin() { api.clearSession(); wx.reLaunch({ url: '/pages/login/index' }); },
  go(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  logout() {
    wx.showModal({
      title: '退出登录', content: '退出后需重新登录才能查看医护数据。',
      confirmText: '退出', confirmColor: '#d93025', cancelText: '取消',
      success: (res) => {
        if (!res.confirm) return;
        api.clearSession();
        wx.removeTabBarBadge({ index: 3 });
        wx.reLaunch({ url: '/pages/login/index' });
      }
    });
  }
});
