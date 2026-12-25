
const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', surgeries: [], surgeryIndex: 0, operId: '',
    pain: 2, activity: '可自主活动', note: '', submitting: false, list: [],
    activityOpts: ['可自主活动', '需搀扶', '卧床为主'] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const [s, d] = await Promise.all([api.surgeries(), api.rehabDiary().catch(() => null)]);
      const surgeries = (Array.isArray(s) ? s : (s && s.list) || [])
        .map(x => Object.assign({}, x, { label: (x.operName || x.name || '手术') + ' · ' + fmt.fmtTime(x.planTime) }));
      const entries = Array.isArray(d) ? d : (d && d.list) || [];
      this.setData({ loading: false, surgeries,
        operId: surgeries[0] ? surgeries[0].operId : '',
        list: entries.map(x => Object.assign({}, x, { timeText: fmt.fmtTime(x.createdAt || x.submittedAt) })) });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  goConsult() { wx.navigateTo({ url: '/pages/consult/index' }); },
  pickSurgery(e) {
    const idx = Number(e.detail.value);
    this.setData({ surgeryIndex: idx, operId: this.data.surgeries[idx].operId });
  },
  painChange(e) { this.setData({ pain: e.detail.value }); },
  chip(e) { if (this.data.submitting) return;
    this.setData({ activity: e.currentTarget.dataset.value }); },
  input(e) { this.setData({ note: e.detail.value }); },
  async submit() {
    if (this.data.submitting) return;
    if (!this.data.operId) { wx.showToast({ title: '暂无手术记录', icon: 'none', duration: 2500 }); return; }
    this.setData({ submitting: true });
    try {
      await api.submitRehabDiary({ operId: this.data.operId, pain: this.data.pain,
        activity: this.data.activity, note: this.data.note });
      this.setData({ note: '' });
      wx.showToast({ title: '日记已记录' });
      await this.load();
    } catch (e) { wx.showToast({ title: e.message || '提交失败', icon: 'none', duration: 2500 }); }
    this.setData({ submitting: false });
  }
});
