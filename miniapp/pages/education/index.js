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
  // loadedStage：列表实际所属阶段，切换失败时页签回退，避免标签与内容不一致
  async load() {
    // 筛选请求序号：快速切换阶段时旧响应不覆盖新筛选结果
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载，切换/返回保留旧列表
    try {
      const data = await api.education(this.data.stage);
      if (seq !== this._seq) return;
      const list = ((data && data.items) || data || []).map(it => Object.assign({}, it, {
        title: fmt.fmtText(it.title), body: fmt.fmtText(it.body),
        stageLabel: fmt.stageLabel(it.stage), updatedText: it.updatedAt ? fmt.fmtList(it.updatedAt, '') : ''
      }));
      this._loaded = true; this._loadedStage = this.data.stage;
      this.setData({ loading: false, error: '', list: Array.isArray(list) ? list : [] });
    } catch (e) { if (seq !== this._seq) return;
      if (this._loaded) this.setData({ loading: false, stage: this._loadedStage || this.data.stage }); // 保留旧列表且页签回退
      else this.setData({ loading: false, error: e.message || '加载失败' }); }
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
