const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', user: null, today: null, pendingCount: null, next: null },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '', user: api.getUser() });
    try {
      const [today, tasks] = await Promise.all([
        api.today(),
        api.notifications().catch(() => null) // 待办数失败不阻断工作台
      ]);
      const next = today && today.next ? Object.assign({}, today.next, {
        timeText: fmt.fmtTime(today.next.planTime)
      }) : null;
      const pendingCount = tasks && tasks.pendingCount != null ? tasks.pendingCount
        : (tasks && tasks.list ? tasks.list.filter(t => t.status !== 'processed').length : null);
      this.setData({ loading: false, today: today || {}, next, pendingCount });
      if (pendingCount > 0) wx.setTabBarBadge({ index: 3, text: String(Math.min(pendingCount, 99)) });
      else wx.removeTabBarBadge({ index: 3 });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  go(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  goTab(e) { wx.switchTab({ url: e.currentTarget.dataset.url }); },
  openNext() {
    if (this.data.next && this.data.next.operId) {
      wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(this.data.next.operId) });
    }
  }
});
