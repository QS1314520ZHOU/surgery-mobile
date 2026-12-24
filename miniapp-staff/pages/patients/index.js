const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', q: '', list: [], total: 0 },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  onInput(e) { this.setData({ q: e.detail.value }); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.patients(this.data.q.trim());
      const list = ((data && data.list) || []).map(p => Object.assign({}, p, {
        timeText: fmt.fmtTime(p.planTime),
        sex: fmt.sexLabel(p.sex)
      }));
      this.setData({ loading: false, list, total: data && data.total != null ? data.total : list.length });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  openPatient(e) {
    const operId = e.currentTarget.dataset.operId;
    if (operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(operId) });
  }
});
