const api = require('../../utils/api');
const fmt = require('../../utils/format');
const config = require('../../utils/config');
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
    const seq = (this._seq = (this._seq || 0) + 1);
    const hasOld = this.data.list.length > 0;
    // 返回时保留旧数据后台刷新，不整页闪 loading
    this.setData({ loading: !hasOld, error: '' });
    try {
      const data = await api.notifications();
      if (seq !== this._seq) return; // 后发先至不覆盖
      const list = ((data && data.list) || []).map(t => Object.assign({}, t, {
        title: fmt.fmtEmbeddedTime(t.title || ''), body: fmt.fmtEmbeddedTime(t.body || ''),
        dueRule: fmt.fmtEmbeddedTime(t.dueRule || ''),
        timeText: fmt.fmtTime(t.time), dueText: t.dueAt ? fmt.fmtTime(t.dueAt) : '',
        processedText: t.processedAt ? fmt.fmtTime(t.processedAt, '') : '',
        statusLabel: fmt.taskStatusLabel(t.status),
        high: t.level === 'high' || t.levelLabel === '高' || !!t.overdue
      })).sort((a, b) => (b.overdue ? 1 : 0) - (a.overdue ? 1 : 0) || (b.high ? 1 : 0) - (a.high ? 1 : 0));
      const pendingCount = data && data.pendingCount != null ? data.pendingCount
        : list.filter(t => t.status !== 'processed').length;
      this.setData({ loading: false, list, pendingCount });
      this.applyFilter();
      if (pendingCount > 0) wx.setTabBarBadge({ index: 3, text: fmt.badgeText(pendingCount) });
      else wx.removeTabBarBadge({ index: 3 });
    } catch (e) {
      if (seq !== this._seq) return;
      if (hasOld) { this.setData({ loading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ loading: false, error: e.message || '加载失败' });
    }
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
        confirmText: '转交', confirmColor: config.confirmColor,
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
    // 标记已处理二次确认
    const ok = await new Promise(r => wx.showModal({
      title: '标记已处理', content: '确认将该待办标记为已处理？',
      confirmText: '确认处理', confirmColor: config.confirmColor, cancelText: '取消',
      success: res => r(!!res.confirm), fail: () => r(false)
    }));
    if (!ok) return;
    return this.run(t, () => api.processTask(t.id), '已处理');
  },
  async run(t, fn, okText) {
    t.busy = true; this.setData({ shown: this.data.shown });
    try { await fn(); wx.showToast({ title: okText }); }
    catch (err) { wx.showToast({ title: err.message || '操作失败', icon: 'none', duration: 2500 }); }
    this.load();
  }
});
