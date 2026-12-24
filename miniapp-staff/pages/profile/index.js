const api = require('../../utils/api');
Page({
  data: { user: null },
  onShow() { if (api.ensureLogin()) this.setData({ user: api.getUser() }); },
  go(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  logout() {
    wx.showModal({
      title: '退出登录', content: '退出后需重新登录才能查看医护数据。',
      success: (res) => {
        if (!res.confirm) return;
        api.clearSession();
        wx.removeTabBarBadge({ index: 3 });
        wx.reLaunch({ url: '/pages/login/index' });
      }
    });
  }
});
