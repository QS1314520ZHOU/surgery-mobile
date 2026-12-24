const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', user: null, today: null, pendingCount: null, next: null, emergency: [], myCases: [] },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '', user: api.getUser() });
    try {
      const [today, tasks, emergency, myCases] = await Promise.all([
        api.today(),
        api.notifications().catch(() => null),
        api.emergency().catch(() => null),
        api.myCases().catch(() => null)
      ]);
      const mapRow = r => Object.assign({}, r, { timeText: fmt.fmtTime(r.planTime) });
      const next = today && today.next ? Object.assign({}, today.next, {
        timeText: fmt.fmtTime(today.next.planTime)
      }) : null;
      const pendingCount = tasks && tasks.pendingCount != null ? tasks.pendingCount
        : (tasks && tasks.list ? tasks.list.filter(t => t.status !== 'processed').length : null);
      this.setData({ loading: false, today: today || {}, next, pendingCount, emergency: ((emergency && emergency.list) || []).map(mapRow), myCases: ((myCases && myCases.list) || []).map(mapRow) });
      if (pendingCount > 0) wx.setTabBarBadge({ index: 3, text: String(Math.min(pendingCount, 99)) });
      else wx.removeTabBarBadge({ index: 3 });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  go(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  goTab(e) { wx.switchTab({ url: e.currentTarget.dataset.url }); },
  openCase(e) {
    const operId = e.currentTarget.dataset.operId;
    if (operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(operId) });
  },
  openNext() {
    if (this.data.next && this.data.next.operId) {
      wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(this.data.next.operId) });
    }
  }
});
