const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', q: '', list: [], shownList: [], total: 0, totalText: '—', pageSize: 20 },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  onInput(e) { this.setData({ q: e.detail.value }); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    const q = this.data.q.trim();
    // 同关键词返回时保留旧数据后台刷新；换关键词整页加载
    const hasOld = this._loadedQ === q && this.data.list.length > 0;
    this.setData({ loading: !hasOld, error: '' });
    try {
      const data = await api.patients(q);
      if (seq !== this._seq) return; // 后发先至不覆盖
      const list = ((data && data.list) || []).map(p => Object.assign({}, p, {
        timeText: fmt.fmtTime(p.planTime),
        roomText: fmt.roomLabel(p.operRoom),
        avatarText: fmt.firstChar(p.name),
        sex: fmt.sexLabel(p.sex)
      }));
      this._loadedQ = q;
      const total = data && data.total != null ? data.total : list.length;
      this.setData({ loading: false, list, shownList: list.slice(0, this.data.pageSize),
        total, totalText: fmt.fmtCount(total) });
    } catch (e) {
      if (seq !== this._seq) return;
      if (hasOld) { this.setData({ loading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ loading: false, error: e.message || '加载失败' });
    }
  },
  loadMore() { this.setData({ shownList: this.data.list.slice(0, this.data.shownList.length + this.data.pageSize) }); },
  onReachBottom() { if (this.data.shownList.length < this.data.list.length) this.loadMore(); },
  openPatient(e) {
    const operId = e.currentTarget.dataset.operId;
    if (operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(operId) });
  }
});
