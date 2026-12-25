const api = require('../../utils/api');
const fmt = require('../../utils/format');
const DAYS = [{ key: 7, label: '近7天' }, { key: 14, label: '近14天' }, { key: 30, label: '近30天' }];
function formatStatsAnswer(a) {
  if (!a) return null;
  if (!a.recognized) {
    return { recognized: false, message: a.message || '无法识别该统计问题',
      parseModeLabel: a.parseMode === 'llm' ? 'AI识别' : a.parseMode === 'rule' ? '规则识别' : '',
      options: a.options || [] };
  }
  const c = a.conditions || {};
  const lines = [];
  const r = a.result;
  if (Array.isArray(r)) {
    if (!r.length) lines.push('该条件下暂无数据');
    r.forEach(row => {
      if (row.dept != null) lines.push(row.dept + '：' + (row.count || 0) + ' 台');
      else if (row.reason != null) lines.push(row.reason + '：' + (row.count || 0) + ' 台 · ' + fmt.fmtRate(row.rate));
      else if (row.room != null) lines.push(row.room + '：' + (row.count || 0) + ' 台' +
        (row.avgTurnoverMinutes == null ? '，周转样本不足' : '，平均周转 ' + row.avgTurnoverMinutes + ' 分钟'));
      else lines.push(JSON.stringify(row));
    });
  } else if (r && typeof r === 'object') {
    if (r.label) lines.push(r.label + '：' + fmt.fmtRate(r.rate) +
      (r.denominator != null ? '（' + (r.numerator || 0) + '/' + r.denominator + '）' : ''));
    if (r.definition) lines.push('口径：' + r.definition);
    if (!lines.length) lines.push(JSON.stringify(r));
  } else if (r != null) lines.push(String(r));
  else lines.push('暂无结果');
  const meta = a.meta || {};
  return { recognized: true,
    parseModeLabel: a.parseMode === 'llm' ? 'AI识别' : a.parseMode === 'rule' ? '规则识别' : '',
    conditionText: '指标 ' + (a.matchedKeyword || c.metricKey || '') + ' · 近' + (c.days || a.days || '') +
      '天 · 科室 ' + (c.dept || '全部') + (a.deptMatched === false ? '（未匹配到该科室）' : ''),
    lines, note: a.note || '', cancelReasonNote: a.cancelReasonNote || '',
    metaText: [meta.period, meta.source].filter(Boolean).join(' · ') };
}
Page({
  data: { loading: true, error: '', daysList: DAYS, days: 14, stats: null, metrics: [],
    cancelReasons: [], deptVolume: [], roomUtilization: [], metaText: '',
    byPerson: [], byPersonNote: '', workloadNote: '',
    statsQuestion: '', statsQuerying: false, statsAnswer: null, statsQueryError: '',
    issues: [], issuesLoading: true, issuesError: '', openCount: 0, notes: {},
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
      const workload = (s && s.workload) || {};
      const byPerson = workload.byPerson || {};
      this.setData({ loading: false, stats: s || {}, metrics, cancelReasons,
        deptVolume: (s && s.deptVolume) || [], roomUtilization: (s && s.roomUtilization) || [],
        byPerson: byPerson.list || [], byPersonNote: byPerson.note || '',
        workloadNote: workload.utilizationNote || '',
        metaText: [meta.period, meta.source, meta.generatedAt ? '生成 ' + fmt.fmtTime(meta.generatedAt) : '']
          .filter(Boolean).join(' · '),
        definitionText: meta.definition || (s && s.definition) || '' });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  async loadIssues() {
    this.setData({ issuesLoading: true });
    try {
      const data = await api.qualityIssues();
      const issues = ((data && data.list) || []).map(i => Object.assign({}, i, {
        statusLabel: fmt.qualityStatusLabel(i.status),
        tagClass: i.status === 'closed' ? 'mint' : i.status === 'rectified' ? 'amber' : 'danger'
      }));
      this.setData({ issues, issuesLoading: false, issuesError: '',
        openCount: data && data.openCount != null ? data.openCount
          : issues.filter(i => i.status !== 'closed').length });
    } catch (e) { this.setData({ issuesLoading: false, issuesError: e.message || '整改列表加载失败' }); }
  },
  onStatsQuestion(e) { this.setData({ statsQuestion: e.detail.value }); },
  askStatsExample(e) {
    const q = e.currentTarget.dataset.q;
    this.setData({ statsQuestion: q });
    this.queryStats(q);
  },
  async queryStats(qArg) {
    const question = (typeof qArg === 'string' ? qArg : this.data.statsQuestion || '').trim();
    if (!question || this.data.statsQuerying) {
      if (!question) wx.showToast({ title: '请输入统计问题', icon: 'none', duration: 2500 });
      return;
    }
    this.setData({ statsQuerying: true, statsQueryError: '', statsAnswer: null });
    try {
      const a = await api.statsQuery(question);
      this.setData({ statsAnswer: formatStatsAnswer(a) });
    } catch (e) { this.setData({ statsQueryError: e.message || '查询失败，请重试' }); }
    this.setData({ statsQuerying: false });
  },
  toggleForm() { this.setData({ showForm: !this.data.showForm }); },
  onForm(e) { this.setData({ ['form.' + e.currentTarget.dataset.field]: e.detail.value }); },
  onDueDate(e) { this.setData({ 'form.dueDate': e.detail.value }); },
  async createIssue() {
    if (this.data.creating) return;
    const f = this.data.form;
    if (!f.title.trim() || !f.assignee.trim()) {
      wx.showToast({ title: '问题标题与责任人必填', icon: 'none', duration: 2500 }); return;
    }
    this.setData({ creating: true });
    try {
      await api.createQualityIssue({ title: f.title.trim(), assignee: f.assignee.trim(),
        metricKey: f.metricKey.trim() || undefined, detail: f.detail.trim() || undefined,
        dueDate: f.dueDate || undefined });
      wx.showToast({ title: '整改已登记' });
      this.setData({ showForm: false, form: { title: '', assignee: '', metricKey: '', detail: '', dueDate: '' } });
      this.loadIssues();
    } catch (e) { wx.showToast({ title: e.message || '登记失败', icon: 'none', duration: 2500 }); }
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
    if (!issue || issue.busy) return;
    const note = ((this.data.notes[issue.id]) || '').trim();
    if (!note) { wx.showToast({ title: action === 'rectify' ? '请填写整改说明' : '请填写复核意见', icon: 'none', duration: 2500 }); return; }
    issue.busy = true; this.setData({ issues: this.data.issues });
    try {
      if (action === 'rectify') await api.rectifyQualityIssue(issue.id, note);
      else await api.reviewQualityIssue(issue.id, action, note);
      wx.showToast({ title: '已提交' });
    } catch (err) { wx.showToast({ title: err.message || '操作失败', icon: 'none', duration: 2500 }); }
    this.loadIssues();
  }
});
