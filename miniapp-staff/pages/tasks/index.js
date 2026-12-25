const api = require('../../utils/api');
const fmt = require('../../utils/format');
const FILTERS = [
  { key: 'all', label: '全部' }, { key: 'pending', label: '待处理' },
  { key: 'processing', label: '处理中' }, { key: 'processed', label: '已处理' },
  { key: 'overdue', label: '已超时' }
];
Page({
  data: { loading: true, error: '', list: [], shown: [], filters: FILTERS, filter: 'all', pendingCount: 0 },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.notifications();
      const list = ((data && data.list) || []).map(t => Object.assign({}, t, {
        timeText: fmt.fmtTime(t.time), dueText: t.dueAt ? fmt.fmtTime(t.dueAt) : '',
        statusLabel: fmt.taskStatusLabel(t.status),
        high: t.level === 'high' || t.levelLabel === '高' || !!t.overdue
      })).sort((a, b) => (b.overdue ? 1 : 0) - (a.overdue ? 1 : 0) || (b.high ? 1 : 0) - (a.high ? 1 : 0));
      const pendingCount = data && data.pendingCount != null ? data.pendingCount
        : list.filter(t => t.status !== 'processed').length;
      this.setData({ loading: false, list, pendingCount });
      this.applyFilter();
      if (pendingCount > 0) wx.setTabBarBadge({ index: 3, text: String(Math.min(pendingCount, 99)) });
      else wx.removeTabBarBadge({ index: 3 });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  applyFilter() {
    const f = this.data.filter;
    const shown = this.data.list.filter(t =>
      f === 'all' ? true : f === 'overdue' ? !!t.overdue && t.status !== 'processed'
      : (t.status || 'pending') === f);
    this.setData({ shown });
  },
  setFilter(e) { this.setData({ filter: e.currentTarget.dataset.key }); this.applyFilter(); },
  openPatient(e) {
    const t = this.data.shown[e.currentTarget.dataset.index];
    if (t && t.operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(t.operId) });
  },
  async act(e) {
    const { index, action } = e.currentTarget.dataset;
    const t = this.data.shown[index];
    if (!t || t.busy) return;
    if (action === 'transfer') {
      const res = await new Promise(r => wx.showModal({
        title: '转交待办', editable: true, placeholderText: '接收人姓名',
        confirmText: '转交', confirmColor: '#1e6fd9',
        success: r, fail: () => r({ confirm: false })
      }));
      const toStaff = res.confirm && res.content ? res.content.trim() : '';
      if (!toStaff) {
        if (res.confirm) wx.showToast({ title: '请填写接收人姓名', icon: 'none', duration: 2500 });
        return;
      }
      return this.run(t, () => api.transferTask(t.id, toStaff), '已转交');
    }
    if (action === 'claim') return this.run(t, () => api.claimTask(t.id), '已认领');
    return this.run(t, () => api.processTask(t.id), '已处理');
  },
  async run(t, fn, okText) {
    t.busy = true; this.setData({ shown: this.data.shown });
    try { await fn(); wx.showToast({ title: okText }); }
    catch (err) { wx.showToast({ title: err.message || '操作失败', icon: 'none', duration: 2500 }); }
    this.load();
  }
});
