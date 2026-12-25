const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
const config = require('../../utils/config');
Page({
  data: { loading: true, error: '', list: [], allList: [], unread: 0, fontClass: '',
    filter: 'all', filters: [{ k: 'all', label: '全部' }, { k: 'change', label: '排班变更' },
      { k: 'progress', label: '进度' }, { k: 'needAck', label: '需确认' }, { k: 'unread', label: '未读' }] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1); // 列表请求序号防竞态覆盖
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载
    try {
      const data = await api.messages();
      if (seq !== this._seq) return;
      const list = ((data && data.list) || []).map(m => Object.assign({}, m, {
        title: fmt.fmtText(m.title), content: fmt.fmtText(m.content),
        typeLabel: fmt.messageTypeLabel(m.type), timeText: fmt.fmtList(m.time, ''),
        ackedText: m.ackedAt ? fmt.fmtDetail(m.ackedAt, '') : '',
        // 无跳转目标的消息不摆箭头，避免假入口（内容已在卡片内完整展示）
        tappable: m.type === 'schedule_change' || m.type === 'change'
          || m.type === 'consult_reply' || m.type === 'consult' || !!m.operId
      }));
      list.sort((a, b) => ((b.needAck && !b.ackedAt) ? 1 : 0) - ((a.needAck && !a.ackedAt) ? 1 : 0)
        || (a.read ? 1 : 0) - (b.read ? 1 : 0));
      const unread = (data && data.unreadCount != null) ? data.unreadCount : list.filter(m => !m.read).length;
      this._loaded = true;
      this.setData({ loading: false, error: '', allList: list, unread }); this.applyFilter();
      if (unread > 0) wx.setTabBarBadge({ index: 2, text: fmt.fmtBadge(unread) });
      else wx.removeTabBarBadge({ index: 2 });
    } catch (e) { if (seq !== this._seq) return;
      if (this._loaded) this.setData({ loading: false }); // 保留旧列表
      else this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  setFilter(e) { this.setData({ filter: e.currentTarget.dataset.k }); this.applyFilter(); },
  applyFilter() {
    const f = this.data.filter;
    const list = (this.data.allList || []).filter(m => f === 'all' ? true
      : f === 'change' ? (m.type === 'schedule_change' || m.type === 'change' || m.type === 'schedule')
      : f === 'progress' ? m.type === 'progress'
      : f === 'needAck' ? (m.needAck && !m.ackedAt)
      : !m.read);
    this.setData({ list });
  },
  async tapMessage(e) {
    const m = this.data.list[e.currentTarget.dataset.index];
    if (!m) return;
    if (!m.read) {
      try { await api.markMessageRead(m.id); }
      catch (err) { wx.showToast({ title: '标记已读失败', icon: 'none', duration: 2500 }); }
      this.load();
    }
    if (m.type === 'schedule_change' || m.type === 'change') {
      // 变更详情：先展示变更内容，再进进度页
      wx.showModal({ title: m.title || '排班变更', content: m.content || '安排有变更，请查看手术进度确认。',
        confirmText: '查看进度', cancelText: '知道了', confirmColor: config.colors.primary,
        success: r => { if (r.confirm && m.operId) wx.navigateTo({
          url: '/pages/progress/index?operId=' + encodeURIComponent(m.operId) }); } });
      return;
    }
    if (m.type === 'consult_reply' || m.type === 'consult') {
      wx.navigateTo({ url: '/pages/consult/index' }); return; }
    if (m.type === 'postop') { wx.navigateTo({ url: '/pages/followup/index' }); return; }
    if (m.operId) wx.navigateTo({ url: '/pages/progress/index?operId=' + encodeURIComponent(m.operId) });
  },
  async ack(e) {
    const m = this.data.list[e.currentTarget.dataset.index];
    if (!m || m.acking) return;
    // 待办类二次确认
    const ok = await new Promise(res => wx.showModal({ title: '确认收到',
      content: '确认已收到「' + (m.title || '该通知') + '」？', confirmText: '确认收到',
      confirmColor: config.colors.primary, success: r => res(r.confirm) }));
    if (!ok) return;
    m.acking = true; this.setData({ list: this.data.list });
    try { await api.ackMessage(m.id); wx.showToast({ title: '已确认收到' }); }
    catch (err) { wx.showToast({ title: err.message || '确认失败', icon: 'none', duration: 2500 }); }
    await this.load();
  }
});
