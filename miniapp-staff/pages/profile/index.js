const api = require('../../utils/api');
const fmt = require('../../utils/format');
const config = require('../../utils/config');
Page({
  data: { user: null, loading: true, error: '', avatarText: '医' },
  onShow() { this.load(); },
  onPullDownRefresh() { this.load(); wx.stopPullDownRefresh(); },
  load() {
    // 已有旧数据时后台刷新，不整页闪 loading
    this.setData({ loading: !this.data.user, error: '' });
    if (!api.ensureLogin()) { this.setData({ loading: false, error: '登录状态已失效，请重新登录。' }); return; }
    const user = api.getUser();
    if (!user) { this.setData({ loading: false, user: null, error: '未读取到登录信息，请重新登录。' }); return; }
    this.setData({ loading: false, user, avatarText: fmt.firstChar(user.trueName || user.loginName, '医') });
  },
  relogin() { api.clearSession(); wx.reLaunch({ url: '/pages/login/index' }); },
  go(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  showGuide(e) {
    wx.showModal({ title: e.currentTarget.dataset.title, content: e.currentTarget.dataset.content,
      showCancel: false, confirmText: '知道了' });
  },
  logout() {
    wx.showModal({
      title: '退出登录', content: '退出后需重新登录才能查看医护数据。',
      confirmText: '退出', confirmColor: config.dangerColor, cancelText: '取消',
      success: (res) => {
        if (!res.confirm) return;
        api.clearSession();
        wx.removeTabBarBadge({ index: 3 });
        wx.reLaunch({ url: '/pages/login/index' });
      }
    });
  }
});
