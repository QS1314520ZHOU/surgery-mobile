const api = require('../../utils/api');
const fmt = require('../../utils/format');
const DAYS = [{ key: 7, label: '近7天' }, { key: 14, label: '近14天' }, { key: 30, label: '近30天' }];
Page({
  data: { loading: true, error: '', daysList: DAYS, days: 14, stats: null, metrics: [],
    cancelReasons: [], deptVolume: [], roomUtilization: [], metaText: '',
    issues: [], issuesError: '', openCount: 0, notes: {},
    showForm: false, form: { title: '', assignee: '', metricKey: '', detail: '', dueDate: '' }, creating: false },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  setDays(e) { this.setData({ days: e.currentTarget.dataset.key }); this.loadStats(); },
  async load() { await Promise.all([this.loadStats(), this.loadIssues()]); },
  async loadStats() {
    this.setData({ loading: true, error: '' });
    try {
      const s = await api.stats(this.data.days);
      const metrics = ((s && s.metrics) || []).map(m => Object.assign({}, m, {
        rateText: fmt.fmtRate(m.rate),
        fracText: m.denominator != null ? (m.numerator || 0) + '/' + m.denominator : ''
      }));
      const cancelReasons = ((s && s.cancelReasons) || []).map(r => Object.assign({}, r, {
        rateText: fmt.fmtRate(r.rate) }));
      const meta = (s && s.meta) || {};
      this.setData({ loading: false, stats: s || {}, metrics, cancelReasons,
        deptVolume: (s && s.deptVolume) || [], roomUtilization: (s && s.roomUtilization) || [],
        metaText: [meta.period, meta.source, meta.generatedAt ? '生成 ' + fmt.fmtTime(meta.generatedAt) : '']
          .filter(Boolean).join(' · '),
        definitionText: meta.definition || (s && s.definition) || '' });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  async loadIssues() {
    try {
      const data = await api.qualityIssues();
      const issues = ((data && data.list) || []).map(i => Object.assign({}, i, {
        statusLabel: fmt.qualityStatusLabel(i.status),
        tagClass: i.status === 'closed' ? 'mint' : i.status === 'rectified' ? 'amber' : 'danger'
      }));
      this.setData({ issues, issuesError: '',
        openCount: data && data.openCount != null ? data.openCount
          : issues.filter(i => i.status !== 'closed').length });
    } catch (e) { this.setData({ issuesError: e.message || '整改列表加载失败' }); }
  },
  toggleForm() { this.setData({ showForm: !this.data.showForm }); },
  onForm(e) { this.setData({ ['form.' + e.currentTarget.dataset.field]: e.detail.value }); },
  onDueDate(e) { this.setData({ 'form.dueDate': e.detail.value }); },
  async createIssue() {
    const f = this.data.form;
    if (!f.title.trim() || !f.assignee.trim()) {
      wx.showToast({ title: '问题标题与责任人必填', icon: 'none' }); return;
    }
    this.setData({ creating: true });
    try {
      await api.createQualityIssue({ title: f.title.trim(), assignee: f.assignee.trim(),
        metricKey: f.metricKey.trim() || undefined, detail: f.detail.trim() || undefined,
        dueDate: f.dueDate || undefined });
      wx.showToast({ title: '整改已登记' });
      this.setData({ showForm: false, form: { title: '', assignee: '', metricKey: '', detail: '', dueDate: '' } });
      this.loadIssues();
    } catch (e) { wx.showToast({ title: e.message || '登记失败', icon: 'none' }); }
    this.setData({ creating: false });
  },
  onNote(e) {
    const notes = Object.assign({}, this.data.notes);
    notes[e.currentTarget.dataset.id] = e.detail.value;
    this.setData({ notes });
  },
  async actIssue(e) {
    const { index, action } = e.currentTarget.dataset;
    const issue = this.data.issues[index];
    const note = ((this.data.notes[issue.id]) || '').trim();
    if (!note) { wx.showToast({ title: action === 'rectify' ? '请填写整改说明' : '请填写复核意见', icon: 'none' }); return; }
    if (issue.busy) return;
    issue.busy = true; this.setData({ issues: this.data.issues });
    try {
      if (action === 'rectify') await api.rectifyQualityIssue(issue.id, note);
      else await api.reviewQualityIssue(issue.id, action, note);
      wx.showToast({ title: '已提交' });
    } catch (err) { wx.showToast({ title: err.message || '操作失败', icon: 'none' }); }
    this.loadIssues();
  }
});
