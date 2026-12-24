const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', list: [], unread: 0 },
  onShow() { this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.messages();
      const list = ((data && data.list) || []).map(m => Object.assign({}, m, {
        typeLabel: fmt.messageTypeLabel(m.type), timeText: fmt.fmtTime(m.time),
        ackedText: m.ackedAt ? fmt.fmtTime(m.ackedAt) : ''
      }));
      list.sort((a, b) => ((b.needAck && !b.ackedAt) ? 1 : 0) - ((a.needAck && !a.ackedAt) ? 1 : 0)
        || (a.read ? 1 : 0) - (b.read ? 1 : 0));
      const unread = (data && data.unreadCount != null) ? data.unreadCount : list.filter(m => !m.read).length;
      this.setData({ loading: false, list, unread });
      if (unread > 0) wx.setTabBarBadge({ index: 2, text: String(Math.min(unread, 99)) });
      else wx.removeTabBarBadge({ index: 2 });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  async tapMessage(e) {
    const m = this.data.list[e.currentTarget.dataset.index];
    if (!m) return;
    if (!m.read) { try { await api.markMessageRead(m.id); } catch (err) {} this.load(); }
    if (m.operId) wx.navigateTo({ url: '/pages/progress/index?operId=' + encodeURIComponent(m.operId) });
  },
  async ack(e) {
    const m = this.data.list[e.currentTarget.dataset.index];
    if (!m || m.acking) return;
    m.acking = true; this.setData({ list: this.data.list });
    try { await api.ackMessage(m.id); wx.showToast({ title: '已确认收到' }); }
    catch (err) { wx.showToast({ title: err.message || '确认失败', icon: 'none' }); }
    this.load();
  }
});
