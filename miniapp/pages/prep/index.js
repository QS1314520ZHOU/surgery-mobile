
const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', prep: null, operId: '', acking: false,
    publishedText: '', ackText: '', verifiedText: '' },
  onLoad(opts) { this.setData({ operId: (opts && opts.operId) || '' }); },
  onShow() { this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      let operId = this.data.operId;
      if (!operId) {
        const list = await api.surgeries();
        const surgeries = Array.isArray(list) ? list : (list && list.list) || [];
        const s = surgeries.find(x => x.phase !== 'done') || surgeries[0];
        operId = s ? s.operId : '';
      }
      if (!operId) { this.setData({ loading: false, prep: null }); return; }
      const prep = await api.prep(operId);
      this.setData({ loading: false, operId, prep,
        publishedText: prep.publishedAt ? fmt.fmtTime(prep.publishedAt) : '',
        ackText: prep.acknowledgedAt ? fmt.fmtTime(prep.acknowledgedAt) : '',
        verifiedText: prep.staffVerifiedAt ? fmt.fmtTime(prep.staffVerifiedAt) : '' });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  async ack() {
    if (this.data.acking || !this.data.prep) return;
    this.setData({ acking: true });
    try {
      await api.ackPrep(this.data.operId, this.data.prep.contentVersion);
      wx.showToast({ title: '已确认阅读' });
      this.load();
    } catch (e) { wx.showToast({ title: e.message || '确认失败', icon: 'none' }); }
    this.setData({ acking: false });
  }
});
