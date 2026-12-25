// 手术麻醉医护端小程序入口（与患者端 miniapp/ 共用后端、独立 AppID）
const api = require('./utils/api');
const fmt = require('./utils/format');
App({
  globalData: { eventsSince: 0, baselined: false },
  onShow() { this.startPolling(); },
  onHide() { this.stopPolling(); },
  // 30 秒事件轮询更新待办角标（与 H5 realtime 同口径）；失败静默，下次重试
  startPolling() {
    this.stopPolling();
    const tick = () => {
      if (!api.getToken()) {
        // 退出登录后重置基线，避免下一账号沿用旧游标漏报/误报
        this.globalData.eventsSince = 0;
        this.globalData.baselined = false;
        this._badgeCount = null;
        return;
      }
      if (this._polling) return; // 上一轮未返回不叠发
      this._polling = true;
      api.events(this.globalData.eventsSince || undefined).then(d => {
        if (d && d.serverTime) this.globalData.eventsSince = d.serverTime;
        const n = d && d.pendingCount;
        if (n != null && n !== this._badgeCount) {
          this._badgeCount = n;
          if (n > 0) wx.setTabBarBadge({ index: 3, text: fmt.badgeText(n) });
          else wx.removeTabBarBadge({ index: 3 });
        }
        if (d && d.events && d.events.length && this.globalData.baselined) {
          wx.showToast({ title: fmt.fmtEmbeddedTime(d.events[0].title || '有新的待办动态'), icon: 'none', duration: 2500 });
        }
        this.globalData.baselined = true;
      }).catch(() => {}).then(() => { this._polling = false; });
    };
    tick();
    this._timer = setInterval(tick, 30000);
  },
  stopPolling() { if (this._timer) { clearInterval(this._timer); this._timer = null; } }
});
