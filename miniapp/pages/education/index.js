const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', stage: 'all', list: [], openId: '',
    stages: [{ k: 'all', label: '全部' }, { k: 'preop', label: '术前' },
      { k: 'day', label: '手术当天' }, { k: 'postop', label: '术后' }] },
  onShow() { this.load(); },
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
  toggle(e) {
    const id = e.currentTarget.dataset.id;
    this.setData({ openId: this.data.openId === id ? '' : id });
  }
});
