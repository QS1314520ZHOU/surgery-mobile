const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', invalid: '', view: null, token: '', fontClass: '' },
  onLoad(q) { this.setData({ token: (q && q.token) || '' }); },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load();
    // 家属等候页 60 秒自动刷新（与 H5 家属页/小程序进度页一致），失效后停止。
    this.stopTimer();
    this._timer = setInterval(() => { if (!this.data.invalid) this.load(); }, 60000); },
  onHide() { this.stopTimer(); },
  onUnload() { this.stopTimer(); },
  stopTimer() { if (this._timer) { clearInterval(this._timer); this._timer = null; } },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!this.data.token) { this.setData({ loading: false, invalid: '链接缺少授权信息' }); return; }
    if (!this._loaded) this.setData({ loading: true, error: '', invalid: '' }); // loading 仅首载
    try {
      const v = await api.familyView(this.data.token);
      if (seq !== this._seq) return;
      // 详情口径；节点时间线今日 HH:mm；roomName 已含「手术间」不重复拼接
      v.planTimeText = fmt.fmtDetail(v.planTime, '待定');
      v.roomText = fmt.fmtRoom(v.roomName);
      v.estimatedText = v.estimatedEndTime ? fmt.fmtDetail(v.estimatedEndTime, '') : '';
      v.updatedText = v.updatedAt ? fmt.fmtTimeline(v.updatedAt, '') : '';
      v.phaseLabel = fmt.fmtText(v.phaseLabel);
      v.waitingTip = fmt.fmtText(v.waitingTip);
      (v.nodes || []).forEach(n => { n.label = fmt.fmtText(n.label);
        n.timeText = n.time ? fmt.fmtTimeline(n.time, '') : ''; });
      this._loaded = true;
      this.setData({ loading: false, error: '', invalid: '', view: v });
    } catch (e) {
      if (seq !== this._seq) return;
      if (this._loaded && !(e.code === 410 || e.code === 404)) {
        this.setData({ loading: false }); return; } // 刷新失败保留旧进度（失效/无效仍提示）
      const msg = e.message || '';
      if (e.code === 410 || /过期|撤销|失效/.test(msg)) this.setData({ loading: false, invalid: '授权已过期或被撤销，请联系患者重新分享' });
      else if (e.code === 404) this.setData({ loading: false, invalid: '链接无效，请确认分享链接完整' });
      else this.setData({ loading: false, error: msg || '加载失败' });
    }
  },
  onShareAppMessage() {
    // 分享标题脱敏，不含姓名/诊断/手术名称
    return { title: '手术进度查看', path: '/pages/family/index?token=' + encodeURIComponent(this.data.token) };
  }
});
