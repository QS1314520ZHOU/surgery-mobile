const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', stage: 'all', list: [], openId: '',
    stages: [{ k: 'all', label: '全部' }, { k: 'preop', label: '术前' },
      { k: 'day', label: '手术当天' }, { k: 'postop', label: '术后' }] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  setStage(e) { this.setData({ stage: e.currentTarget.dataset.k }); this.load(); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.education(this.data.stage);
      const list = ((data && data.items) || data || []).map(it => Object.assign({}, it, {
        stageLabel: fmt.stageLabel(it.stage), updatedText: it.updatedAt ? fmt.fmtDate(it.updatedAt) : ''
      }));
      this.setData({ loading: false, list: Array.isArray(list) ? list : [] });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  readAloud(e) {
    // 小程序无内置中文 TTS：退回文字版并展开全文，不假装朗读
    this.setData({ openId: e.currentTarget.dataset.id });
    wx.showToast({ title: '小程序暂不支持朗读，已展开文字版', icon: 'none', duration: 2500 });
  },
  toggle(e) {
    const id = e.currentTarget.dataset.id;
    this.setData({ openId: this.data.openId === id ? '' : id });
  }
});
