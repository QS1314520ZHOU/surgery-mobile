// 手术麻醉医护端小程序入口（与患者端 miniapp/ 共用后端、独立 AppID）
const api = require('./utils/api');
const fmt = require('./utils/format');
App({
  globalData: { user: null, eventsSince: 0 },
  onLaunch() {
    this.globalData.user = api.getUser();
  },
  onShow() { this.startPolling(); },
  onHide() { this.stopPolling(); },
  // 30 秒事件轮询更新待办角标（与 H5 realtime 同口径）；失败静默，下次重试
  startPolling() {
    this.stopPolling();
    const tick = () => {
      if (!api.getToken()) return;
      api.events(this.globalData.eventsSince || undefined).then(d => {
        if (d && d.serverTime) this.globalData.eventsSince = d.serverTime;
        const n = d && d.pendingCount;
        if (n > 0) wx.setTabBarBadge({ index: 3, text: fmt.badgeText(n) });
        else if (n === 0) wx.removeTabBarBadge({ index: 3 });
        if (d && d.events && d.events.length && this.globalData.baselined) {
          wx.showToast({ title: d.events[0].title || '有新的待办动态', icon: 'none', duration: 2500 });
        }
        this.globalData.baselined = true;
      }).catch(() => {});
    };
    tick();
    this._timer = setInterval(tick, 30000);
  },
  stopPolling() { if (this._timer) { clearInterval(this._timer); this._timer = null; } },
  hasToken() { return !!api.getToken(); }
});
