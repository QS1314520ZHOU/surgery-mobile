const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', progress: null, operId: '', updatedText: '' },
  onLoad(q) { this.setData({ operId: (q && q.operId) || '' }); },
  onShow() { this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      let operId = this.data.operId;
      if (!operId) {
        const data = await api.surgeries();
        const list = Array.isArray(data) ? data : (data && data.list) || [];
        if (!list.length) { this.setData({ loading: false, progress: null }); return; }
        operId = list[0].operId;
      }
      const p = await api.progress(operId);
      p.planTimeText = fmt.fmtTime(p.planTime);
      p.estimatedText = p.estimatedEndTime ? fmt.fmtTime(p.estimatedEndTime) : '';
      (p.nodes || []).forEach(n => { n.timeText = n.time ? fmt.fmtTime(n.time) : ''; });
      this.setData({ loading: false, progress: p, operId,
        updatedText: p.updatedAt ? fmt.fmtTime(p.updatedAt) : '' });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  }
});
