const api = require('../../utils/api');
const fmt = require('../../utils/format');

Page({
  data: { loading: true, error: '', bound: false, surgery: null, prep: null,
    unread: 0, needAck: null, planTimeText: '', shortcuts: [
      { key: 'education', label: '健康宣教', url: '/pages/education/index' },
      { key: 'consult', label: '咨询留言', url: '/pages/consult/index' },
      { key: 'messages', label: '消息通知', url: '/pages/messages/index', tab: true },
      { key: 'profile', label: '家属授权', url: '/pages/profile/index', tab: true }
    ] },
  onShow() { this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    if (!api.getToken()) { this.setData({ loading: false, bound: false }); return; }
    this.setData({ loading: true, error: '', bound: true });
    try {
      const list = await api.surgeries();
      const surgeries = Array.isArray(list) ? list : (list && list.list) || [];
      const surgery = surgeries.find(s => s.phase !== 'done') || surgeries[0] || null;
      let prep = null;
      if (surgery) { try { prep = await api.prep(surgery.operId); } catch (e) {} }
      let unread = 0, needAck = null;
      try {
        const m = await api.messages();
        const msgs = (m && m.list) || [];
        unread = (m && m.unreadCount != null) ? m.unreadCount : msgs.filter(x => !x.read).length;
        needAck = msgs.find(x => x.needAck && !x.ackedAt) || null;
        if (unread > 0) wx.setTabBarBadge({ index: 2, text: String(Math.min(unread, 99)) });
        else wx.removeTabBarBadge({ index: 2 });
      } catch (e) {}
      this.setData({ loading: false, surgery, prep, unread, needAck,
        planTimeText: surgery ? fmt.fmtTime(surgery.planTime) : '' });
    } catch (e) {
      this.setData({ loading: false, error: e.message || '加载失败' });
    }
  },
  goProgress() {
    const s = this.data.surgery;
    if (s) wx.navigateTo({ url: '/pages/progress/index?operId=' + encodeURIComponent(s.operId) });
  },
  goShortcut(e) {
    const item = this.data.shortcuts[e.currentTarget.dataset.index];
    if (item.tab) wx.switchTab({ url: item.url });
    else wx.navigateTo({ url: item.url });
  },
  goBind() { wx.navigateTo({ url: '/pages/bind/index' }); },
  async ackNeed() {
    const m = this.data.needAck;
    if (!m || this.data.acking) return;
    this.setData({ acking: true });
    try { await api.ackMessage(m.id); wx.showToast({ title: '已确认收到' }); this.load(); }
    catch (e) { wx.showToast({ title: e.message || '确认失败', icon: 'none' }); }
    this.setData({ acking: false });
  }
});
