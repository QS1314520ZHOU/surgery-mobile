const api = require('../../utils/api');
const fmt = require('../../utils/format');
const ai = require('../../utils/ai');
const DAYS = [{ key: 7, label: '近7天' }, { key: 14, label: '近14天' }, { key: 30, label: '近30天' }];
function formatStatsAnswer(a) {
  if (!a) return null;
  if (!a.recognized) {
    return { recognized: false, message: fmt.fmtEmbeddedTime(a.message || '无法识别该统计问题'),
      parseModeLabel: a.parseMode === 'llm' ? 'AI识别' : a.parseMode === 'rule' ? '规则识别' : '',
      options: a.options || [] };
  }
  const c = a.conditions || {};
  const lines = [];
  const r = a.result;
  if (Array.isArray(r)) {
    if (!r.length) lines.push('该条件下暂无数据');
    r.forEach(row => {
      if (row.dept != null) lines.push(row.dept + '：' + fmt.fmtCount(row.count) + ' 台');
      else if (row.reason != null) lines.push(row.reason + '：' + fmt.fmtCount(row.count) + ' 台 · ' + fmt.fmtRate(row.rate));
      else if (row.room != null) lines.push(fmt.roomLabel(row.room) + '：' + fmt.fmtCount(row.count) + ' 台' +
        (row.avgTurnoverMinutes == null ? '，周转样本不足' : '，平均周转 ' + fmt.fmtMinutes(row.avgTurnoverMinutes) + ' 分钟'));
      else lines.push('该行结果字段未识别，请联系管理员核对统计口径');
    });
  } else if (r && typeof r === 'object') {
    if (r.label) lines.push(r.label + '：' + fmt.fmtRate(r.rate) +
      (r.denominator != null ? '（' + fmt.fmtCount(r.numerator) + '/' + fmt.fmtCount(r.denominator) + '）' : ''));
    if (r.definition) lines.push('口径：' + r.definition);
    if (!lines.length) lines.push('该结果字段未识别，请联系管理员核对统计口径');
  } else if (r != null) lines.push(String(r));
  else lines.push('暂无结果');
  const meta = a.meta || {};
  return { recognized: true,
    parseModeLabel: a.parseMode === 'llm' ? 'AI识别' : a.parseMode === 'rule' ? '规则识别' : '',
    conditionText: '指标 ' + (a.matchedKeyword || c.metricKey || '') + ' · 近' + (c.days || a.days || '') +
      '天 · 科室 ' + (c.dept || '全部') + (a.deptMatched === false ? '（未匹配到该科室）' : ''),
    lines: lines.map(l => fmt.fmtEmbeddedTime(l)), note: fmt.fmtEmbeddedTime(a.note || ''),
    cancelReasonNote: fmt.fmtEmbeddedTime(a.cancelReasonNote || ''),
    metaText: [fmt.fmtPeriodText(meta.period), meta.source].filter(Boolean).join(' · ') };
}
Page({
  data: { loading: true, error: '', daysList: DAYS, days: 14, stats: null, metrics: [],
    cancelReasons: [], deptVolume: [], roomUtilization: [], metaText: '',
    byPerson: [], byPersonNote: '', workloadNote: '',
    statsQuestion: '', statsQuerying: false, statsAnswer: null, statsQueryError: '', definitionText: '', cancelReasonNoteText: '',
    issues: [], issuesLoading: true, issuesError: '', openCount: 0, notes: {},
    showForm: false, form: { title: '', assignee: '', metricKey: '', detail: '', dueDate: '', dueDateText: '' }, creating: false, invalid: {}, noteInvalidId: '',
    aiQuality: null, aiBusy: false, aiError: '' },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  setDays(e) { this.setData({ days: e.currentTarget.dataset.key }); this.loadStats(); },
  async load() { await Promise.all([this.loadStats(), this.loadIssues()]); },
  async loadStats() {
    const seq = (this._statsSeq = (this._statsSeq || 0) + 1);
    const days = this.data.days;
    // 同周期返回时保留旧数据后台刷新；换周期整页加载
    const hasOld = this._loadedDays === days && !!this.data.stats;
    this.setData({ loading: !hasOld, error: '' });
    try {
      const s = await api.stats(days);
      if (seq !== this._statsSeq) return; // 后发先至不覆盖
      const metrics = ((s && s.metrics) || []).map(m => Object.assign({}, m, {
        rateText: fmt.fmtRate(m.rate),
        fracText: m.denominator != null ? fmt.fmtCount(m.numerator) + '/' + fmt.fmtCount(m.denominator) : ''
      }));
      const cancelReasons = ((s && s.cancelReasons) || []).map(r => Object.assign({}, r, {
        rateText: fmt.fmtRate(r.rate), countText: fmt.fmtCount(r.count) }));
      const meta = (s && s.meta) || {};
      const workload = (s && s.workload) || {};
      const byPerson = workload.byPerson || {};
      this._loadedDays = days;
      this.setData({ loading: false, stats: s || {}, metrics, cancelReasons,
        deptVolume: ((s && s.deptVolume) || []).map(d => Object.assign({}, d, { countText: fmt.fmtCount(d.count) })),
        roomUtilization: ((s && s.roomUtilization) || []).map(r => Object.assign({}, r, {
          roomText: fmt.roomLabel(r.room), countText: fmt.fmtCount(r.count),
          avgText: fmt.fmtMinutes(r.avgTurnoverMinutes), medianText: fmt.fmtMinutes(r.medianTurnoverMinutes),
          samplesText: fmt.fmtCount(r.turnoverSamples) })),
        byPerson: (byPerson.list || []).map(p => Object.assign({}, p, {
          avatarText: fmt.firstChar(p.staffName, '医'), totalText: fmt.fmtCount(p.total),
          visitAssignedText: fmt.fmtCount(p.visitAssigned), visitCompletedText: fmt.fmtCount(p.visitCompleted),
          taskClaimedText: fmt.fmtCount(p.taskClaimed), taskProcessedText: fmt.fmtCount(p.taskProcessed),
          checkConfirmedText: fmt.fmtCount(p.checkConfirmed), handoverConfirmedText: fmt.fmtCount(p.handoverConfirmed),
          consultRepliedText: fmt.fmtCount(p.consultReplied), prepPublishedText: fmt.fmtCount(p.prepPublished) })),
        byPersonNote: fmt.fmtEmbeddedTime(byPerson.note || ''),
        workloadNote: fmt.fmtEmbeddedTime(workload.utilizationNote || ''),
        cancelReasonNoteText: fmt.fmtEmbeddedTime((s && s.cancelReasonNote) || ''),
        metaText: [fmt.fmtPeriodText(meta.period), meta.source,
          meta.generatedAt ? '生成 ' + fmt.fmtDateTime(meta.generatedAt, '') : '']
          .filter(Boolean).join(' · '),
        definitionText: fmt.fmtEmbeddedTime(meta.definition || (s && s.definition) || '') });
    } catch (e) {
      if (seq !== this._statsSeq) return;
      if (hasOld) { this.setData({ loading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ loading: false, error: e.message || '加载失败' });
    }
  },
  async loadIssues() {
    const seq = (this._issuesSeq = (this._issuesSeq || 0) + 1);
    const hasOld = this.data.issues.length > 0;
    this.setData({ issuesLoading: !hasOld });
    try {
      const data = await api.qualityIssues();
      if (seq !== this._issuesSeq) return;
      const issues = ((data && data.list) || []).map(i => Object.assign({}, i, {
        statusLabel: fmt.qualityStatusLabel(i.status),
        dueDateText: i.dueDate ? fmt.fmtDate(i.dueDate, '') : '',
        tagClass: i.status === 'closed' ? 'mint' : i.status === 'rectified' ? 'amber' : 'danger'
      }));
      this.setData({ issues, issuesLoading: false, issuesError: '',
        openCount: data && data.openCount != null ? data.openCount
          : issues.filter(i => i.status !== 'closed').length });
    } catch (e) {
      if (seq !== this._issuesSeq) return;
      if (hasOld) { this.setData({ issuesLoading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ issuesLoading: false, issuesError: e.message || '整改列表加载失败' });
    }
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
    const seq = (this._querySeq = (this._querySeq || 0) + 1);
    this.setData({ statsQuerying: true, statsQueryError: '' });
    try {
      const a = await api.statsQuery(question);
      if (seq !== this._querySeq) return;
      this.setData({ statsAnswer: formatStatsAnswer(a) });
    } catch (e) {
      if (seq !== this._querySeq) return;
      this.setData({ statsQueryError: e.message || '查询失败，请重试' });
    }
    if (seq === this._querySeq) this.setData({ statsQuerying: false });
  },
  // ---- AI 质控分析草稿：findings + suggestions + 草稿，可复制，不自动登记整改 ----
  async genAiQuality() {
    if (this.data.aiBusy) return;
    const days = this.data.days;
    this.setData({ aiBusy: true, aiError: '' });
    try {
      const r = (await api.aiQualityAnalysis(days)) || {};
      const findings = (Array.isArray(r.findings) ? r.findings : []).map(f => ({
        label: (f && f.label) || '指标', value: ai.valueText(f && f.value),
        comment: fmt.fmtEmbeddedTime((f && f.comment) || '') }));
      const suggestions = (Array.isArray(r.suggestions) ? r.suggestions : [])
        .map(ai.suggestionText).filter(Boolean);
      const draft = (r.draftText || '').trim() || [
        findings.map(f => f.label + '：' + f.value + (f.comment ? '（' + f.comment + '）' : '')).join('\n'),
        suggestions.length ? '建议：\n' + suggestions.map((x, i) => (i + 1) + '. ' + x).join('\n') : ''
      ].filter(Boolean).join('\n');
      this.setData({ aiQuality: { modeLabel: ai.modeLabel(r.mode), modeClass: ai.modeTagClass(r.mode),
        model: r.mode === 'llm' ? (r.model || '') : '',
        note: fmt.fmtEmbeddedTime(r.note || ''), days, findings, suggestions, draft } });
      wx.showToast({ title: findings.length || suggestions.length || draft ? '质控分析已生成' : '未生成质控分析',
        icon: 'none', duration: 2000 });
    } catch (e) {
      this.setData({ aiError: e.message || '生成失败，请重试' });
    }
    this.setData({ aiBusy: false });
  },
  onAiQualityDraft(e) { this.setData({ 'aiQuality.draft': e.detail.value }); },
  copyAiQuality() { ai.copyText(this.data.aiQuality && this.data.aiQuality.draft, '质控分析已复制'); },
  toggleForm() { this.setData({ showForm: !this.data.showForm }); },
  onForm(e) { this.setData({ ['form.' + e.currentTarget.dataset.field]: e.detail.value, invalid: {} }); },
  onDueDate(e) { this.setData({ 'form.dueDate': e.detail.value, 'form.dueDateText': fmt.fmtDate(e.detail.value, '') }); },
  async createIssue() {
    if (this.data.creating) return;
    const f = this.data.form;
    if (!f.title.trim() || !f.assignee.trim()) {
      this.setData({ invalid: { title: !f.title.trim(), assignee: !f.assignee.trim() } });
      wx.showToast({ title: '问题标题与责任人必填', icon: 'none', duration: 2500 }); return;
    }
    const lenErr = fmt.lenError(f.detail.trim(), 4000, '问题详情');
    if (lenErr) { wx.showToast({ title: lenErr, icon: 'none', duration: 2500 }); return; }
    this.setData({ creating: true });
    try {
      await api.createQualityIssue({ title: f.title.trim(), assignee: f.assignee.trim(),
        metricKey: f.metricKey.trim() || undefined, detail: f.detail.trim() || undefined,
        dueDate: f.dueDate || undefined });
      wx.showToast({ title: '整改已登记' });
      this.setData({ showForm: false, form: { title: '', assignee: '', metricKey: '', detail: '', dueDate: '', dueDateText: '' } });
      this.loadIssues();
    } catch (e) { wx.showToast({ title: e.message || '登记失败', icon: 'none', duration: 2500 }); }
    this.setData({ creating: false });
  },
  onNote(e) {
    const id = e.currentTarget.dataset.id;
    const val = e.detail.value || '';
    const notes = Object.assign({}, this.data.notes);
    notes[id] = val;
    const issues = this.data.issues.map(it =>
      it.id === id ? Object.assign({}, it, { noteLen: val.length }) : it);
    this.setData({ notes, issues, noteInvalidId: '' });
  },
  async actIssue(e) {
    const { index, action } = e.currentTarget.dataset;
    const issue = this.data.issues[index];
    if (!issue || issue.busy) return;
    const note = ((this.data.notes[issue.id]) || '').trim();
    if (!note) { this.setData({ noteInvalidId: issue.id });
      wx.showToast({ title: action === 'rectify' ? '请填写整改说明' : '请填写复核意见', icon: 'none', duration: 2500 }); return; }
    const noteErr = fmt.lenError(note, 500, action === 'rectify' ? '整改说明' : '复核意见');
    if (noteErr) { this.setData({ noteInvalidId: issue.id });
      wx.showToast({ title: noteErr, icon: 'none', duration: 2500 }); return; }
    issue.busy = true; this.setData({ issues: this.data.issues });
    try {
      if (action === 'rectify') await api.rectifyQualityIssue(issue.id, note);
      else await api.reviewQualityIssue(issue.id, action, note);
      wx.showToast({ title: '已提交' });
    } catch (err) { wx.showToast({ title: err.message || '操作失败', icon: 'none', duration: 2500 }); }
    this.loadIssues();
  }
});
