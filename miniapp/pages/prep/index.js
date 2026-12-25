
const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', prep: null, operId: '', acking: false,
    publishedText: '', ackText: '', verifiedText: '', memo: '', versionChanged: false, fontClass: '' },
  onLoad(opts) { this.setData({ operId: (opts && opts.operId) || '' }); },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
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
      let memo = '', versionChanged = false;
      try { memo = wx.getStorageSync('prep_memo_' + operId) || '';
        const ackedVersion = wx.getStorageSync('prep_acked_version_' + operId);
        versionChanged = !!(prep.acknowledgedAt && ackedVersion && prep.contentVersion
          && String(ackedVersion) !== String(prep.contentVersion)); } catch (e) {}
      this.setData({ loading: false, operId, prep,
        publishedText: prep.publishedAt ? fmt.fmtTime(prep.publishedAt) : '',
        ackText: prep.acknowledgedAt ? fmt.fmtTime(prep.acknowledgedAt) : '',
        verifiedText: prep.staffVerifiedAt ? fmt.fmtTime(prep.staffVerifiedAt) : '', memo, versionChanged });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  goPage(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  memoInput(e) { const v = e.detail.value; this.setData({ memo: v });
    try { wx.setStorageSync('prep_memo_' + this.data.operId, v); } catch (err) {} },
  async ack() {
    if (this.data.acking || !this.data.prep) return;
    this.setData({ acking: true });
    try {
      await api.ackPrep(this.data.operId, this.data.prep.contentVersion);
      try { wx.setStorageSync('prep_acked_version_' + this.data.operId,
        this.data.prep.contentVersion || ''); } catch (e) {}
      wx.showToast({ title: '已确认阅读' });
      await this.load();
    } catch (e) { wx.showToast({ title: e.message || '确认失败', icon: 'none', duration: 2500 }); }
    this.setData({ acking: false });
  }
});
