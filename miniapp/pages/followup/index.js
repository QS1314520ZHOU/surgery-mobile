
const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', tasks: [], history: [], dueRule: '',
    formOperId: '', painScore: 2, nausea: '无', mobility: '可自主活动', sleep: '尚可',
    comment: '', submitting: false,
    nauseaOpts: ['无', '轻微', '明显'], mobilityOpts: ['可自主活动', '需搀扶', '卧床为主'],
    sleepOpts: ['好', '尚可', '差'] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const [t, h] = await Promise.all([
        api.surveyTasks().catch(() => null), api.surveys().catch(() => null)]);
      const tasks = ((t && t.list) || []).map(x => Object.assign({}, x, {
        dueText: x.dueAt ? fmt.fmtTime(x.dueAt) : '',
        statusLabel: x.status === 'submitted' ? '已提交' : '待填写' }));
      const history = ((h && h.list) || []).map(x => Object.assign({}, x, {
        timeText: fmt.fmtTime(x.submittedAt || x.createdAt) }));
      const pending = tasks.find(x => x.status !== 'submitted');
      this.setData({ loading: false, tasks, history, dueRule: (t && t.dueRule) || '',
        formOperId: this.data.formOperId || (pending ? pending.operId : '') });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  chooseTask(e) { this.setData({ formOperId: e.currentTarget.dataset.operId }); },
  painChange(e) { this.setData({ painScore: e.detail.value }); },
  chip(e) { if (this.data.submitting) return;
    const d = {}; d[e.currentTarget.dataset.field] = e.currentTarget.dataset.value; this.setData(d); },
  input(e) { this.setData({ comment: e.detail.value }); },
  async submit() {
    if (this.data.submitting) return;
    if (!this.data.formOperId) { wx.showToast({ title: '暂无待填随访任务', icon: 'none', duration: 2500 }); return; }
    this.setData({ submitting: true });
    try {
      await api.submitSurvey({ operId: this.data.formOperId, painScore: this.data.painScore,
        nausea: this.data.nausea, mobility: this.data.mobility, sleep: this.data.sleep,
        comment: this.data.comment,
        idempotencyKey: 'mp-' + this.data.formOperId + '-' + Date.now() });
      this.setData({ comment: '', formOperId: '' });
      wx.showToast({ title: '随访已提交' });
      await this.load();
    } catch (e) { wx.showToast({ title: e.message || '提交失败', icon: 'none', duration: 2500 }); }
    this.setData({ submitting: false });
  }
});
