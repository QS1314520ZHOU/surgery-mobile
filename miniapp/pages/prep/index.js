const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
const config = require('../../utils/config');
Page({
  data: { loading: true, error: '', prep: null, operId: '', acking: false,
    publishedText: '', ackText: '', verifiedText: '', memo: '', versionChanged: false, fontClass: '',
    noFoodText: '', noWaterText: '', versionText: '', errMemo: false },
  onLoad(opts) { this.setData({ operId: (opts && opts.operId) || '' }); },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载
    try {
      let operId = this.data.operId;
      if (!operId) {
        const list = await api.surgeries();
        const surgeries = Array.isArray(list) ? list : (list && list.list) || [];
        // 与首页所选手术保持一致（home_oper_id），否则首页看 B 台、准备页确认 A 台。
        let savedId = ''; try { savedId = wx.getStorageSync('home_oper_id') || ''; } catch (e) {}
        const s = surgeries.find(x => x.operId === savedId)
          || surgeries.find(x => x.phase !== 'done' && x.phase !== 'cancelled')
          || surgeries[0];
        operId = s ? s.operId : '';
      }
      if (!operId) { if (seq !== this._seq) return;
        this._loaded = true; this.setData({ loading: false, prep: null }); return; }
      const prep = await api.prep(operId);
      let memo = '', versionChanged = false;
      try { memo = wx.getStorageSync('prep_memo_' + operId) || '';
        const ackedVersion = wx.getStorageSync('prep_acked_version_' + operId);
        versionChanged = !!(prep.acknowledgedAt && ackedVersion && prep.contentVersion
          && String(ackedVersion) !== String(prep.contentVersion)); } catch (e) {}
      // 医护新发布版本未确认（后端 publishedAckStatus=pending）同样须再次确认。
      if (prep.publishedAckStatus === 'pending') versionChanged = true;
      if (seq !== this._seq) return;
      this._loaded = true;
      // 详情/记录口径 yyyy-MM-dd HH:mm；禁食时间为后端原始串，前端格式化不直出
      prep.stageTitle = fmt.fmtText(prep.stageTitle);
      prep.stageBody = fmt.fmtText(prep.stageBody);
      prep.source = fmt.fmtText(prep.source);
      (prep.publishedItems || []).concat(prep.checklist || []).forEach(it => {
        it.title = fmt.fmtText(it.title); it.detail = fmt.fmtText(it.detail); });
      const fasting = prep.fasting || {};
      this.setData({ loading: false, error: '', operId, prep,
        noFoodText: fasting.noFoodBy ? fmt.fmtDetail(fasting.noFoodBy, '') : '',
        noWaterText: fasting.noWaterBy ? fmt.fmtDetail(fasting.noWaterBy, '') : '',
        versionText: fmt.fmtVersion(prep.contentVersion),
        publishedText: prep.publishedAt ? fmt.fmtDetail(prep.publishedAt, '') : '',
        ackText: prep.acknowledgedAt ? fmt.fmtDetail(prep.acknowledgedAt, '') : '',
        verifiedText: prep.staffVerifiedAt ? fmt.fmtDetail(prep.staffVerifiedAt, '') : '', memo, versionChanged });
    } catch (e) { if (seq !== this._seq) return;
      if (this._loaded) this.setData({ loading: false }); // 保留旧准备事项
      else this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  goPage(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  memoInput(e) { const v = e.detail.value;
    const over = v.length > 300; // 超限明确提示且不保存超长备忘
    this.setData({ memo: v, errMemo: over });
    if (over) return;
    try { wx.setStorageSync('prep_memo_' + this.data.operId, v); } catch (err) {} },
  async ack() {
    if (this.data.acking || !this.data.prep) return;
    if (this.data.ackText && !this.data.versionChanged) return;
    // 阅读回执二次确认
    const ok = await new Promise(res => wx.showModal({ title: '阅读确认',
      content: '确认已阅读准备事项？', confirmText: '确认', confirmColor: config.colors.primary,
      success: r => res(r.confirm) }));
    if (!ok) return;
    this.setData({ acking: true });
    try {
      await api.ackPrep(this.data.operId, this.data.prep.contentVersion, this.data.prep.publishedVersion);
      try { wx.setStorageSync('prep_acked_version_' + this.data.operId,
        this.data.prep.contentVersion || ''); } catch (e) {}
      wx.showToast({ title: '已确认阅读' });
      await this.load();
    } catch (e) { wx.showToast({ title: e.message || '确认失败', icon: 'none', duration: 2500 }); }
    this.setData({ acking: false });
  }
});
