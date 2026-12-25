// 手术麻醉患者端小程序入口
const api = require('./utils/api');
const fmt = require('./utils/format');

App({
  globalData: { userInfo: null, eventsSince: 0 },
  onLaunch() {
    // 已绑定则直接进首页（tabBar 首页为默认页）；未绑定由首页引导去绑定页。
    // 家属分享页免绑定，不在此拦截。
  },
  onShow() { this.startPolling(); },
  onHide() { this.stopPolling(); },
  // 30 秒轮询更新消息未读角标；失败静默，下次重试
  startPolling() {
    this.stopPolling();
    const tick = () => {
      if (!api.getToken()) return;
      api.events(this.globalData.eventsSince || undefined).then(d => {
        if (d && d.serverTime) this.globalData.eventsSince = d.serverTime;
        const n = d && d.unreadCount;
        if (n > 0) wx.setTabBarBadge({ index: 2, text: fmt.fmtBadge(n) }) // 角标封顶 99+;
        else if (n === 0) wx.removeTabBarBadge({ index: 2 });
      }).catch(() => {});
    };
    tick();
    this._timer = setInterval(tick, 30000);
  },
  stopPolling() { if (this._timer) { clearInterval(this._timer); this._timer = null; } },
  // 供页面判断登录态
  hasToken() { return !!api.getToken(); }
});
