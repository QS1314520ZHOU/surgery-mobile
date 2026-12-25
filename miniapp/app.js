// 手术麻醉患者端小程序入口
const api = require('./utils/api');
const fmt = require('./utils/format');

App({
  globalData: { eventsSince: 0 },
  onShow() { this.startPolling(); },
  onHide() { this.stopPolling(); },
  // 30 秒轮询更新消息未读角标；失败静默，下次重试
  startPolling() {
    this.stopPolling();
    const tick = () => {
      if (!api.getToken() || this._ticking) return;
      // 咨询页前台时由咨询页轮询 events 并更新角标，避免同周期重复请求
      const pages = getCurrentPages();
      if (pages.length && pages[pages.length - 1].route === 'pages/consult/index') return;
      this._ticking = true;
      const baselined = !!this.globalData.eventsSince;
      api.events(this.globalData.eventsSince || undefined).then(d => {
        if (d && d.serverTime) this.globalData.eventsSince = d.serverTime;
        const n = d && d.unreadCount;
        if (n > 0) wx.setTabBarBadge({ index: 2, text: fmt.fmtBadge(n) }) // 角标封顶 99+;
        else if (n === 0) wx.removeTabBarBadge({ index: 2 });
        // 准备发布/问卷审核不产生站内消息未读，靠事件提示；首次只建基线不误报旧事件。
        if (baselined && d && Array.isArray(d.events)) {
          const hit = d.events.find(e => e.type === 'prep_published'
            || e.type === 'questionnaire_review' || e.type === 'consult_reply'
            || e.type === 'consult_transfer');
          if (hit) wx.showToast({ title: hit.title || '您有新的更新', icon: 'none', duration: 2500 });
        }
      }).catch(() => { /* 静默，下个周期重试 */ })
        .then(() => { this._ticking = false; });
    };
    tick();
    this._timer = setInterval(tick, 30000);
  },
  stopPolling() { if (this._timer) { clearInterval(this._timer); this._timer = null; } }
});
