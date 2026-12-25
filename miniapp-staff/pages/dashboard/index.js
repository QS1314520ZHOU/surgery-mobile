const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', user: null, today: null, pendingCount: null, next: null, emergency: [], myCases: [], visitPending: null, consultPending: null, handoverPending: null, workSummary: null, summaryError: '', emergencyFailed: false, myCasesFailed: false, avatarText: '医', dateText: '今日', todayCounts: null },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    const hasOld = !!this.data.today;
    const user = api.getUser();
    // 返回时保留旧数据后台刷新，不整页闪 loading
    this.setData({ loading: !hasOld, error: '', user,
      avatarText: fmt.firstChar(user && (user.trueName || user.loginName), '医') });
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
      if (seq !== this._seq) return; // 后发先至不覆盖
      const mapRow = r => Object.assign({}, r, { timeText: fmt.fmtTime(r.planTime),
        roomText: fmt.roomLabel(r.operRoom), avatarText: fmt.firstChar(r.name) });
      const next = today && today.next ? Object.assign({}, today.next, {
        timeText: fmt.fmtTime(today.next.planTime), roomText: fmt.roomLabel(today.next.operRoom),
        avatarText: fmt.firstChar(today.next.name)
      }) : null;
      const t = today || {};
      const todayCounts = { total: fmt.fmtCount(t.total), inProgress: fmt.fmtCount(t.inProgress),
        done: fmt.fmtCount(t.done), urgent: fmt.fmtCount(t.urgent), pending: fmt.fmtCount(t.pending) };
      const pendingCount = tasks && tasks.pendingCount != null ? tasks.pendingCount
        : (tasks && tasks.list ? tasks.list.filter(t => t.status !== 'processed').length : null);
      this.setData({ loading: false, today: today || {}, next, pendingCount,
        visitPending: visits ? (visits.pendingCount != null ? visits.pendingCount : (visits.list || []).length) : null,
        consultPending: consult ? (consult.pendingCount != null ? consult.pendingCount : (consult.list || []).length) : null,
        handoverPending: handovers ? (handovers.pendingInCount == null ? null : handovers.pendingInCount) : null,
        dateText: fmt.fmtDate(t.date, '今日'), todayCounts,
        workSummary: summary ? Object.assign({}, summary, {
          summaryText: fmt.fmtEmbeddedTime((summary.mode === 'llm' && summary.aiSummary) ? summary.aiSummary : (summary.summary || '')),
          note: fmt.fmtEmbeddedTime(summary.note || ''),
          dateText: fmt.fmtDate(summary.date, ''),
          pendingText: fmt.fmtCount(summary.pendingCount),
          highText: fmt.fmtCount(summary.highPriorityCount), overdueText: fmt.fmtCount(summary.overdueCount),
          sections: (summary.sections || []).map(sec => Object.assign({}, sec,
            { pendingText: fmt.fmtCount(sec.pendingCount), countText: fmt.fmtCount(sec.count) })),
          modeLabel: summary.mode === 'llm' ? 'AI 生成' : '模板汇总' }) : null,
        summaryError: summary ? '' : '工作汇总加载失败',
        emergencyFailed: !emergency, myCasesFailed: !myCases,
        emergency: ((emergency && emergency.list) || []).map(mapRow), myCases: ((myCases && myCases.list) || []).map(mapRow) });
      // 待办数未知（请求失败）时不动角标，避免误清
      if (pendingCount != null) {
        if (pendingCount > 0) wx.setTabBarBadge({ index: 3, text: fmt.badgeText(pendingCount) });
        else wx.removeTabBarBadge({ index: 3 });
      }
    } catch (e) {
      if (seq !== this._seq) return;
      if (hasOld) { this.setData({ loading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ loading: false, error: e.message || '加载失败' });
    }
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
