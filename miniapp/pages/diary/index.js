const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', surgeries: [], surgeryIndex: 0, surgeryLabel: '', operId: '',
    pain: 2, activity: '可自主活动', note: '', submitting: false, list: [], errNote: false, staleText: '',
    activityOpts: ['可自主活动', '需搀扶', '卧床为主'] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载，保留已填内容
    try {
      const s = await api.surgeries();
      const surgeries = (Array.isArray(s) ? s : (s && s.list) || [])
        .map(x => Object.assign({}, x, { label: (x.operName || x.name || '手术') + ' · ' + fmt.fmtList(x.planTime, '待定') }));
      // 返回页面保留已选手术
      let idx = surgeries.findIndex(x => x.operId === this.data.operId);
      // 默认选术后手术（与后端 isPostopPhase 一致），不默认落到术前/已取消手术。
      if (idx < 0) idx = surgeries.findIndex(x => ['done', 'outRoom', 'anesEnd', 'operEnd'].includes(x.phase));
      if (idx < 0) idx = surgeries.findIndex(x => x.phase !== 'cancelled');
      if (idx < 0) idx = 0;
      const operId = surgeries[idx] ? surgeries[idx].operId : '';
      // 日记按手术查询（后端必填 operId）；失败保留旧记录并提示，不误报「暂无日记」
      let list = this.data.list, staleText = '';
      if (operId) {
        try {
          const d = await api.rehabDiary(operId);
          const entries = Array.isArray(d) ? d : (d && d.list) || [];
          list = entries.map(x => Object.assign({}, x, {
            timeText: fmt.fmtDetail(x.createdAt || x.submittedAt, ''),
            painText: fmt.fmtPain(x.pain) }));
        } catch (e) { staleText = list.length ? '日记记录刷新失败，以下为此前记录' : '日记记录刷新失败，请下拉重试'; }
      } else list = [];
      if (seq !== this._seq) return;
      this._loaded = true;
      this.setData({ loading: false, error: '', surgeries, surgeryIndex: idx,
        surgeryLabel: (surgeries[idx] && surgeries[idx].label) || '',
        operId, list, staleText });
    } catch (e) { if (seq !== this._seq) return;
      if (this._loaded) this.setData({ loading: false }); // 保留旧记录
      else this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  goConsult() { wx.navigateTo({ url: '/pages/consult/index' }); },
  pickSurgery(e) {
    const idx = Number(e.detail.value);
    this.setData({ surgeryIndex: idx,
      surgeryLabel: (this.data.surgeries[idx] && this.data.surgeries[idx].label) || '',
      operId: this.data.surgeries[idx].operId, list: [] });
    this.load(); // 日记按所选手术重新查询
  },
  painChange(e) { this.setData({ pain: e.detail.value }); },
  chip(e) { if (this.data.submitting) return;
    this.setData({ activity: e.currentTarget.dataset.value }); },
  input(e) { this.setData({ note: e.detail.value, errNote: false }); },
  async submit() {
    if (this.data.submitting) return;
    if (!this.data.operId) { wx.showToast({ title: '暂无手术记录', icon: 'none', duration: 2500 }); return; }
    if ((this.data.note || '').length > 1000) { this.setData({ errNote: true });
      wx.showToast({ title: '备注不能超过 1000 字（当前 ' + this.data.note.length + ' 字）', icon: 'none', duration: 2500 }); return; }
    this.setData({ submitting: true });
    try {
      const entry = { operId: this.data.operId, pain: this.data.pain,
        activity: this.data.activity, note: this.data.note };
      const sig = JSON.stringify(entry);
      if (sig !== this._idemSig) {
        this._idemSig = sig;
        this._idemKey = 'mp-rd-' + Date.now() + '-' + Math.random().toString(36).slice(2, 12);
      }
      await api.submitRehabDiary(Object.assign({}, entry, { idempotencyKey: this._idemKey }));
      this._idemKey = ''; this._idemSig = '';
      this.setData({ note: '' });
      wx.showToast({ title: '日记已记录' });
      await this.load();
    } catch (e) { wx.showToast({ title: e.message || '提交失败', icon: 'none', duration: 2500 }); }
    this.setData({ submitting: false });
  }
});
