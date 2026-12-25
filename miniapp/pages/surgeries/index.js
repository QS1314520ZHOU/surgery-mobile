const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', list: [], current: null },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!api.getToken()) { wx.navigateTo({ url: '/pages/bind/index' }); return; }
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载
    try {
      const data = await api.surgeries();
      const list = (Array.isArray(data) ? data : (data && data.list) || [])
        .map(s => Object.assign({}, s, { planTimeText: fmt.fmtList(s.planTime, '待定'),
          roomText: fmt.fmtRoom(s.operRoom),
          actualStartTimeText: s.actualStartTime ? fmt.fmtList(s.actualStartTime, '') : '' }));
      if (seq !== this._seq) return;
      const current = list.find(s => s.phase !== 'done' && s.phase !== 'cancelled') || list[0] || null;
      this._loaded = true;
      this.setData({ loading: false, error: '', list, current });
    } catch (e) { if (seq !== this._seq) return;
      // 刷新失败保留旧列表；首载失败才整页报错
      if (this._loaded) this.setData({ loading: false });
      else this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  goPage(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  goProgress(e) {
    wx.navigateTo({ url: '/pages/progress/index?operId=' + encodeURIComponent(e.currentTarget.dataset.id) });
  },
  goPrep() {
    const c = this.data.current;
    wx.navigateTo({ url: '/pages/prep/index' + (c ? '?operId=' + encodeURIComponent(c.operId) : '') });
  }
});
