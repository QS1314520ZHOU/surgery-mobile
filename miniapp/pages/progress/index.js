const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', progress: null, operId: '', updatedText: '', fontClass: '' },
  onLoad(q) { this.setData({ operId: (q && q.operId) || '' }); },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load();
    this.stopTimer(); this._timer = setInterval(() => this.load(true), 60000); },
  onHide() { this.stopTimer(); },
  onUnload() { this.stopTimer(); },
  stopTimer() { if (this._timer) { clearInterval(this._timer); this._timer = null; } },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load(silent) {
    if (!silent) this.setData({ loading: true, error: '' });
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
      (p.nodes || []).forEach(n => { n.timeText = n.time ? fmt.fmtTime(n.time) : '未记录';
        n.sourceText = n.source || (n.time ? '医院记录' : ''); });
      this.setData({ loading: false, progress: p, operId,
        updatedText: fmt.fmtTime(p.updatedAt || Date.now()) });
    } catch (e) { if (!this.data.progress) this.setData({ loading: false, error: e.message || '加载失败' });
      else this.setData({ loading: false }); }
  }
});
