const api = require('../../utils/api');
const fmt = require('../../utils/format');
const CHECK_ITEMS = ['身份/腕带核对', '禁食禁饮确认', '过敏史复核', '麻醉方式知情', '术前用药确认', '设备与抢救车就绪'];
const DOC_TYPES = [
  { key: 'mazuiDan', label: '麻醉单' }, { key: 'shuQianDan', label: '术前单' },
  { key: 'fuSuDan', label: '复苏单' }, { key: 'shuHouZhenTongPeiFang', label: '术后镇痛' }
];
const Q_LABELS = { allergy: '过敏史', medication: '用药情况', fasting: '禁食禁饮', smoking: '吸烟情况',
  drinking: '饮酒情况', chronic: '慢性病', note: '补充说明' };
function kvRows(obj, labels) {
  if (!obj || typeof obj !== 'object') return [];
  return Object.keys(labels).filter(k => obj[k] != null && obj[k] !== '')
    .map(k => ({ label: labels[k], value: String(obj[k]) }));
}
Page({
  data: {
    operId: '', loading: true, error: '', detail: null, basicRows: [], nodes: [],
    completeness: null, completenessError: '', missingText: '',
    checks: [], checksError: '',
    docTypes: DOC_TYPES, docType: '', doc: null, docLoading: false, docError: '',
    questionnaire: null, qRows: [], qError: '', qComment: '', qBusy: '',
    summary: '', summarySources: [], summaryMeta: '', summaryError: '', summaryBusy: '', aiDraft: '', aiMode: '', aiModel: '',
    reviewComment: '', prep: null, prepHistory: [], prepError: '', prepItems: [{ title: '', detail: '' }], prepBusy: false
  },
  onLoad(options) { this.setData({ operId: options.operId || '' }); },
  onShow() { if (api.ensureLogin() && this.data.operId) this.loadAll(); },
  onPullDownRefresh() { this.loadAll().then(() => wx.stopPullDownRefresh()); },
  async loadAll() {
    this.setData({ loading: true, error: '' });
    try {
      const d = await api.patientDetail(this.data.operId);
      const p = (d && d.patient) || {}, s = (d && d.schedule) || {}, a = (d && d.applied) || {};
      const basicRows = kvRows(Object.assign({}, p, s, a), {
        name: '姓名', sex: '性别', strAge: '年龄', visitID: '住院号', srcDeptName: '科室',
        shuQianZhenDuan: '术前诊断', operName: '手术名称', mazuiMethod: '麻醉方式',
        operRoom: '手术间', planTime: '计划时间', asa: 'ASA', BMI: 'BMI'
      }).map(r => {
        if (r.label === '计划时间') return { label: r.label, value: fmt.fmtTime(r.value) };
        if (r.label === '性别') return { label: r.label, value: fmt.sexLabel(r.value) || r.value };
        return r;
      });
      const nodes = (((d || {}).timeline || {}).nodes || []).map(n =>
        Object.assign({}, n, { timeText: n.time ? fmt.fmtTime(n.time) : '' }));
      this.setData({ loading: false, detail: d || {}, basicRows, nodes,
        phaseLabel: ((d || {}).timeline || {}).phaseLabel || '' });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); return; }
    // 以下区块独立加载，失败不阻断详情
    this.loadCompleteness(); this.loadChecks(); this.loadQuestionnaire(); this.loadSummary(); this.loadPrep();
  },
  async loadCompleteness() {
    try {
      const c = await api.completeness(this.data.operId);
      const items = ((c && c.items) || []).map(i => Object.assign({}, i, {
        statusLabel: i.status === 'ok' ? '已齐全' : i.status === 'missing' ? '缺项' : '待确认',
        tagClass: i.status === 'ok' ? 'mint' : i.status === 'missing' ? 'amber' : 'grey'
      }));
      const ok = c && c.okCount != null ? c.okCount : items.filter(i => i.status === 'ok').length;
      const total = c && c.total != null ? c.total : items.length;
      const missing = ((c && c.missing) || []).map(m => typeof m === 'string' ? m : (m.label || m.key)).filter(Boolean);
      this.setData({ completeness: { items, ok, total, percent: total ? Math.round(ok / total * 100) : 0 },
        missingText: missing.join('、'), completenessError: '' });
    } catch (e) { this.setData({ completenessError: e.message || '资料完整性加载失败' }); }
  },
  async loadChecks() {
    try {
      const data = await api.checks(this.data.operId);
      const saved = {};
      ((data && data.list) || []).forEach(c => { saved[c.item] = c; });
      const checks = CHECK_ITEMS.map(item => {
        const c = saved[item] || {};
        return { item, checked: !!c.checked, staffName: c.staffName || '',
          timeText: c.updatedAt ? fmt.fmtTime(c.updatedAt) : '', busy: false };
      });
      this.setData({ checks, checksError: '' });
    } catch (e) { this.setData({ checksError: e.message || '核查加载失败' }); }
  },
  async toggleCheck(e) {
    const idx = e.currentTarget.dataset.index;
    const c = this.data.checks[idx];
    if (!c || c.busy) return;
    const target = !c.checked;
    c.busy = true; this.setData({ checks: this.data.checks });
    try {
      await api.saveCheck(this.data.operId, c.item, target);
      c.checked = target;
      wx.showToast({ title: target ? '已确认' : '已取消' });
      this.loadChecks(); this.loadCompleteness();
    } catch (err) {
      wx.showToast({ title: err.message || '保存失败，已回滚', icon: 'none', duration: 2500 });
      c.busy = false; this.setData({ checks: this.data.checks });
    }
  },
  async loadDoc(e) {
    const type = e.currentTarget.dataset.type;
    this.setData({ docType: type, docLoading: true, docError: '', doc: null });
    try {
      const doc = await api.document(this.data.operId, type);
      const d = doc || {};
      const rows = (d.sections || []).reduce((n, sec) => n + ((sec.rows || []).filter(r => r.value).length), 0);
      this.setData({ docLoading: false, doc: d, docEmpty: !!d.found && rows === 0,
        docMeta: '来源：' + (d.source || '原手术麻醉系统文书（只读）') + ' · 更新时间：' +
          (d.updatedAt ? fmt.fmtTime(d.updatedAt) : '未记录') +
          (d.updatedAtField ? '（字段 ' + d.updatedAtField + '）' : '') +
          (d.createdAt ? ' · 创建：' + fmt.fmtTime(d.createdAt) : '') });
    } catch (err) { this.setData({ docLoading: false, docError: err.message || '文书加载失败' }); }
  },
  async loadQuestionnaire() {
    try {
      const q = await api.questionnaire(this.data.operId);
      const rows = Object.keys(Q_LABELS)
        .filter(k => q && q[k] != null && q[k] !== '')
        .map(k => ({ label: Q_LABELS[k], value: String(q[k]) }));
      this.setData({ questionnaire: q || {}, qRows: rows, qError: '',
        qStatusLabel: fmt.reviewStatusLabel(q && q.reviewStatus) || (rows.length ? '待审核' : ''),
        qComment: (q && (q.reviewComment || q.comment)) || '' });
    } catch (e) { this.setData({ qError: e.message || '问卷加载失败' }); }
  },
  onQComment(e) { this.setData({ qComment: e.detail.value }); },
  async reviewQuestionnaire(e) {
    if (this.data.qBusy) return;
    const status = e.currentTarget.dataset.status;
    if (status === 'need_more' && !this.data.qComment.trim()) {
      wx.showToast({ title: '请填写需补充说明', icon: 'none', duration: 2500 }); return;
    }
    this.setData({ qBusy: status });
    try {
      await api.reviewQuestionnaire(this.data.operId, status, this.data.qComment.trim());
      wx.showToast({ title: status === 'reviewed' ? '已审核通过' : '已退回补充' });
      this.loadQuestionnaire();
    } catch (err) { wx.showToast({ title: err.message || '审核失败', icon: 'none', duration: 2500 }); }
    this.setData({ qBusy: '' });
  },
  async loadPrep() {
    try {
      const p = await api.prepPublish(this.data.operId);
      const cur = (p && p.current) || {};
      const history = ((p && p.history) || []).map(h => Object.assign({}, h, {
        publishedText: h.publishedAt ? fmt.fmtTime(h.publishedAt) : '',
        ackText: h.patientAckStatus === 'acknowledged'
          ? '患者已确认' + (h.patientAckAt ? ' ' + fmt.fmtTime(h.patientAckAt) : '') + '（未读 ' + (h.unreadCount || 0) + '）'
          : '患者尚未确认（未读 ' + (h.unreadCount == null ? 1 : h.unreadCount) + '）',
        itemsText: (h.items || []).map(i => i.title).filter(Boolean).join('、')
      }));
      this.setData({ prep: p || {}, prepError: '', prepHistory: history,
        prepAckText: (p && p.version ? '当前版本 v' + p.version + ' · ' : '') +
          (cur.patientAckStatus === 'acknowledged' || (p && p.patientAckAt)
            ? '患者已确认 ' + fmt.fmtTime(cur.patientAckAt || p.patientAckAt) + '（未读 ' + (cur.unreadCount || 0) + '）'
            : '患者尚未确认（未读 ' + (cur.unreadCount == null ? 1 : cur.unreadCount) + '）') });
    } catch (e) { this.setData({ prepError: e.message || '准备发布加载失败' }); }
  },
  onPrepItem(e) {
    const items = this.data.prepItems.slice();
    items[e.currentTarget.dataset.index][e.currentTarget.dataset.field] = e.detail.value;
    this.setData({ prepItems: items });
  },
  addPrepItem() { this.setData({ prepItems: this.data.prepItems.concat([{ title: '', detail: '' }]) }); },
  async publishPrep() {
    const items = this.data.prepItems.filter(i => i.title.trim())
      .map(i => ({ title: i.title.trim(), detail: i.detail.trim() }));
    if (this.data.prepBusy) return;
    if (!items.length) { wx.showToast({ title: '至少填写一条准备事项', icon: 'none', duration: 2500 }); return; }
    this.setData({ prepBusy: true });
    try {
      await api.publishPrep(this.data.operId, items);
      wx.showToast({ title: '已发布给患者' });
      this.setData({ prepItems: [{ title: '', detail: '' }] });
      this.loadPrep(); this.loadCompleteness();
    } catch (e) { wx.showToast({ title: e.message || '发布失败', icon: 'none', duration: 2500 }); }
    this.setData({ prepBusy: false });
  },
  async loadSummary() {
    try {
      const s = await api.summaryDraft(this.data.operId);
      this.setData({ summary: (s && s.content) || '', summaryError: '',
        aiDraft: (s && s.aiDraft) || '', aiMode: (s && s.aiMode) || '', aiModel: (s && s.aiModel) || '',
        summaryMeta: s && s.savedBy ? '保存：' + s.savedBy + ' ' + fmt.fmtTime(s.savedAt) : '',
        summaryReview: s && s.reviewStatus ? fmt.reviewStatusLabel(s.reviewStatus) +
          (s.reviewedBy ? ' · ' + s.reviewedBy : '') : '' });
    } catch (e) { this.setData({ summaryError: e.message || '摘要草稿加载失败' }); }
  },
  onSummaryInput(e) { this.setData({ summary: e.detail.value }); },
  onReviewComment(e) { this.setData({ reviewComment: e.detail.value }); },
  async generateSummary() {
    if (this.data.summaryBusy) return;
    this.setData({ summaryBusy: 'gen' });
    try {
      const s = await api.generateSummary(this.data.operId);
      this.setData({ summary: (s && s.draft) || '', summarySources: (s && s.sources) || [],
        aiDraft: (s && s.aiDraft) || '', aiMode: (s && s.aiMode) || '', aiModel: (s && s.aiModel) || '',
        summaryDisclaimer: (s && s.disclaimer) || '草稿需医护审核后使用，不构成医疗结论。' });
      wx.showToast({ title: '草稿已生成' });
    } catch (e) { wx.showToast({ title: e.message || '生成失败', icon: 'none', duration: 2500 }); }
    this.setData({ summaryBusy: '' });
  },
  adoptAiDraft() {
    if (!this.data.aiDraft) return;
    this.setData({ summary: this.data.aiDraft });
    wx.showToast({ title: '已填入编辑区，未自动保存', icon: 'none', duration: 2500 });
  },
  async saveSummary() {
    if (this.data.summaryBusy) return;
    if (!this.data.summary.trim()) { wx.showToast({ title: '草稿内容为空', icon: 'none', duration: 2500 }); return; }
    this.setData({ summaryBusy: 'save' });
    try {
      await api.saveSummary(this.data.operId, this.data.summary);
      wx.showToast({ title: '已保存（待审核）', icon: 'none', duration: 2500 });
      this.loadSummary();
    } catch (e) { wx.showToast({ title: e.message || '保存失败', icon: 'none', duration: 2500 }); }
    this.setData({ summaryBusy: '' });
  },
  async reviewSummary(e) {
    if (this.data.summaryBusy) return;
    const result = e.currentTarget.dataset.result;
    if (result === 'returned' && !this.data.reviewComment.trim()) {
      wx.showToast({ title: '请填写退回意见', icon: 'none', duration: 2500 }); return;
    }
    this.setData({ summaryBusy: result });
    try {
      await api.reviewSummary(this.data.operId, result, this.data.reviewComment.trim());
      wx.showToast({ title: result === 'approved' ? '审核通过' : '已退回' });
      this.loadSummary();
    } catch (err) { wx.showToast({ title: err.message || '审核失败（未保存的草稿不可审核）', icon: 'none', duration: 2500 }); }
    this.setData({ summaryBusy: '' });
  }
});
