const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', user: null, today: null, pendingCount: null, next: null, emergency: [], myCases: [], visitPending: null, consultPending: null, handoverPending: null, workSummary: null, summaryError: '' },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '', user: api.getUser() });
    try {
      const [today, tasks, emergency, myCases, visits, consult, handovers, summary] = await Promise.all([
        api.today(),
        api.notifications().catch(() => null),
        api.emergency().catch(() => null),
        api.myCases().catch(() => null),
        api.visits('pending').catch(() => null),
        api.consultMessages('pending').catch(() => null),
        api.handovers('in').catch(() => null),
        api.workSummary().catch(() => null)
      ]);
      const mapRow = r => Object.assign({}, r, { timeText: fmt.fmtTime(r.planTime) });
      const next = today && today.next ? Object.assign({}, today.next, {
        timeText: fmt.fmtTime(today.next.planTime)
      }) : null;
      const pendingCount = tasks && tasks.pendingCount != null ? tasks.pendingCount
        : (tasks && tasks.list ? tasks.list.filter(t => t.status !== 'processed').length : null);
      this.setData({ loading: false, today: today || {}, next, pendingCount,
        visitPending: visits ? (visits.pendingCount != null ? visits.pendingCount : (visits.list || []).length) : null,
        consultPending: consult ? (consult.pendingCount != null ? consult.pendingCount : (consult.list || []).length) : null,
        handoverPending: handovers ? (handovers.pendingInCount || 0) : null,
        workSummary: summary ? Object.assign({}, summary, {
          summaryText: (summary.mode === 'llm' && summary.aiSummary) ? summary.aiSummary : (summary.summary || ''),
          modeLabel: summary.mode === 'llm' ? 'AI 生成' : '模板汇总' }) : null,
        summaryError: summary ? '' : '工作汇总加载失败',
        emergency: ((emergency && emergency.list) || []).map(mapRow), myCases: ((myCases && myCases.list) || []).map(mapRow) });
      if (pendingCount > 0) wx.setTabBarBadge({ index: 3, text: String(Math.min(pendingCount, 99)) });
      else wx.removeTabBarBadge({ index: 3 });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  go(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  goSchedule(e) { wx.navigateTo({ url: '/pages/schedule/index?status=' + encodeURIComponent(e.currentTarget.dataset.status || '') }); },
  goTab(e) { wx.switchTab({ url: e.currentTarget.dataset.url }); },
  goSummarySection(e) {
    const entry = e.currentTarget.dataset.entry;
    const map = { tasks: '/pages/tasks/index', consult: '/pages/consult/index?filter=pending',
      visits: '/pages/visits/index?filter=pending', handover: '/pages/handover/index?box=in&unconfirmed=1' };
    const url = map[entry];
    if (!url) return;
    if (entry === 'tasks') wx.switchTab({ url }); else wx.navigateTo({ url });
  },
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
