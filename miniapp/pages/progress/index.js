const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', progress: null, operId: '', updatedText: '', fontClass: '' },
  onLoad(q) { this.setData({ operId: (q && q.operId) || '' }); },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load();
    this.stopTimer(); this._timer = setInterval(() => this.load(), 60000); },
  onHide() { this.stopTimer(); },
  onUnload() { this.stopTimer(); },
  stopTimer() { if (this._timer) { clearInterval(this._timer); this._timer = null; } },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() { // 不收参数：bindtap 会传入事件对象，曾被误当 silent
    if (this._inflight) return; // 定时刷新与手动刷新不并发
    this._inflight = true;
    try { await this._load(); } finally { this._inflight = false; }
  },
  async _load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载，定时/返回后台刷新
    try {
      let operId = this.data.operId;
      if (!operId) {
        const data = await api.surgeries();
        const list = Array.isArray(data) ? data : (data && data.list) || [];
        if (!list.length) { if (seq !== this._seq) return;
          this._loaded = true; this.setData({ loading: false, progress: null }); return; }
        const primary = list.find(s => s.phase !== 'done' && s.phase !== 'cancelled') || list[0];
        operId = primary.operId;
      }
      const p = await api.progress(operId);
      if (seq !== this._seq) return;
      // 详情口径 yyyy-MM-dd HH:mm；节点时间线今日 HH:mm、非今日带月日
      p.planTimeText = fmt.fmtDetail(p.planTime, '待定');
      p.roomText = fmt.fmtRoom(p.operRoom);
      p.estimatedText = p.estimatedEndTime ? fmt.fmtDetail(p.estimatedEndTime, '') : '';
      p.phaseLabel = fmt.fmtText(p.phaseLabel);
      (p.nodes || []).forEach(n => { n.label = fmt.fmtText(n.label);
        n.timeText = n.time ? fmt.fmtTimeline(n.time, '未记录') : '未记录';
        n.sourceText = fmt.fmtText(n.source) || (n.time ? '医院记录' : ''); });
      this._loaded = true;
      this.setData({ loading: false, error: '', progress: p, operId,
        updatedText: fmt.fmtTimeline(p.updatedAt || Date.now(), '') });
    } catch (e) { if (seq !== this._seq) return;
      if (!this._loaded) this.setData({ loading: false, error: e.message || '加载失败' });
      else this.setData({ loading: false }); } // 保留旧进度
  },
  goPrep() {
    wx.navigateTo({ url: '/pages/prep/index?operId=' + encodeURIComponent(this.data.operId) });
  },
  goPage(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); }
});
