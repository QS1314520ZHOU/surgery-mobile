const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', list: [], current: null },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    if (!api.getToken()) { wx.navigateTo({ url: '/pages/bind/index' }); return; }
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.surgeries();
      const list = (Array.isArray(data) ? data : (data && data.list) || [])
        .map(s => Object.assign({}, s, { planTimeText: fmt.fmtTime(s.planTime),
          actualStartTimeText: s.actualStartTime ? fmt.fmtTime(s.actualStartTime) : '' }));
      const current = list.find(s => s.phase !== 'done' && s.phase !== 'cancelled') || list[0] || null;
      this.setData({ loading: false, list, current });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  goPage(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  goProgress(e) {
    wx.navigateTo({ url: '/pages/progress/index?operId=' + encodeURIComponent(e.currentTarget.dataset.id) });
  }
});
