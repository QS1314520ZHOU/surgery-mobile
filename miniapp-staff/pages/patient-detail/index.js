const api = require('../../utils/api');
const fmt = require('../../utils/format');
const ai = require('../../utils/ai');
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
    reviewComment: '', prep: null, prepHistory: [], prepError: '', prepItems: [{ title: '', detail: '' }], prepBusy: false,
    qCommentInvalid: false, reviewCommentInvalid: false, prepTitleInvalid: false, summaryInvalid: false,
    phaseLabel: '', docEmpty: false, docMeta: '', qStatusLabel: '', prepAckText: '',
    summaryReview: '', summaryDisclaimer: '',
    // AI 草稿：术前核查要点（勾选仅本地态）/ 访视记录整理（不自动保存）
    aiCheck: null, aiCheckBusy: false, aiCheckError: '',
    aiVisitInput: '', aiVisit: null, aiVisitBusy: false, aiVisitError: '', aiVisitInvalid: false
  },
  onLoad(options) {
    const operId = (options && options.operId) || '';
    // 缺患者标识时明确报错，不停在无限加载（AI 入口也在详情内容区内）
    this.setData(operId ? { operId } : { operId: '', loading: false, error: '缺少患者标识，请从患者列表进入' });
  },
  onShow() { if (api.ensureLogin() && this.data.operId) this.loadAll(); },
  onPullDownRefresh() { this.loadAll().then(() => wx.stopPullDownRefresh()); },
  async loadAll() {
    const seq = (this._seq = (this._seq || 0) + 1);
    const hasOld = !!this.data.detail;
    // 返回时保留旧数据后台刷新，不整页闪 loading
    this.setData({ loading: !hasOld, error: '' });
    try {
      const d = await api.patientDetail(this.data.operId);
      if (seq !== this._seq) return; // 后发先至不覆盖
      const p = (d && d.patient) || {}, s = (d && d.schedule) || {}, a = (d && d.applied) || {};
      const basicRows = kvRows(Object.assign({}, p, s, a), {
        name: '姓名', sex: '性别', strAge: '年龄', visitID: '住院号', srcDeptName: '科室',
        shuQianZhenDuan: '术前诊断', operName: '手术名称', mazuiMethod: '麻醉方式',
        operRoom: '手术间', planTime: '计划时间', asa: 'ASA', BMI: 'BMI'
      }).map(r => {
        // 详情口径 yyyy-MM-dd HH:mm；手术间统一「X号手术间」
        if (r.label === '计划时间') return { label: r.label, value: fmt.fmtDateTime(r.value, '待定') };
        if (r.label === '手术间') return { label: r.label, value: fmt.roomLabel(r.value) };
        if (r.label === '性别') return { label: r.label, value: fmt.sexLabel(r.value) || r.value };
        return { label: r.label, value: fmt.fmtEmbeddedTime(r.value) };
      });
      const nodes = (((d || {}).timeline || {}).nodes || []).map(n =>
        Object.assign({}, n, { label: fmt.fmtEmbeddedTime(n.label || ''),
          timeText: n.time ? fmt.fmtTimeline(n.time) : '' }));
      this.setData({ loading: false, detail: d || {}, basicRows, nodes,
        phaseLabel: ((d || {}).timeline || {}).phaseLabel || '' });
    } catch (e) {
      if (seq !== this._seq) return;
      if (hasOld) { this.setData({ loading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ loading: false, error: e.message || '加载失败' });
      return;
    }
    // 以下区块独立加载，失败不阻断详情
    this.loadCompleteness(); this.loadChecks(); this.loadQuestionnaire(); this.loadSummary(); this.loadPrep();
  },
  async loadCompleteness() {
    const seq = (this._compSeq = (this._compSeq || 0) + 1);
    try {
      const c = await api.completeness(this.data.operId);
      if (seq !== this._compSeq) return;
      const items = ((c && c.items) || []).map(i => Object.assign({}, i, {
        statusLabel: i.status === 'ok' ? '已齐全' : i.status === 'missing' ? '缺项' : '待确认',
        tagClass: i.status === 'ok' ? 'mint' : i.status === 'missing' ? 'amber' : 'grey'
      }));
      const ok = c && c.okCount != null ? c.okCount : items.filter(i => i.status === 'ok').length;
      const total = c && c.total != null ? c.total : items.length;
      const missing = ((c && c.missing) || []).map(m => typeof m === 'string' ? m : (m.label || m.key)).filter(Boolean);
      this.setData({ completeness: { items, ok: fmt.fmtCount(ok), total: fmt.fmtCount(total),
          percent: total ? Math.round(ok / total * 1000) / 10 : 0,
          percentText: total ? fmt.fmtRate(ok / total) : '—' },
        missingText: missing.join('、'), completenessError: '' });
    } catch (e) { if (seq === this._compSeq) this.setData({ completenessError: e.message || '资料完整性加载失败' }); }
  },
  async loadChecks() {
    const seq = (this._checksSeq = (this._checksSeq || 0) + 1);
    try {
      const data = await api.checks(this.data.operId);
      if (seq !== this._checksSeq) return;
      const saved = {};
      ((data && data.list) || []).forEach(c => { saved[c.item] = c; });
      const checks = CHECK_ITEMS.map(item => {
        const c = saved[item] || {};
        return { item, checked: !!c.checked, staffName: c.staffName || '',
          timeText: c.updatedAt ? fmt.fmtDateTime(c.updatedAt, '') : '', busy: false };
      });
      this.setData({ checks, checksError: '' });
    } catch (e) { if (seq === this._checksSeq) this.setData({ checksError: e.message || '核查加载失败' }); }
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
    const seq = (this._docSeq = (this._docSeq || 0) + 1);
    // 同类型重查保留旧文书后台刷新；切换类型清空，避免张冠李戴
    const keep = this.data.docType === type && !!this.data.doc;
    this.setData({ docType: type, docLoading: !keep, docError: '', doc: keep ? this.data.doc : null });
    try {
      const doc = await api.document(this.data.operId, type);
      if (seq !== this._docSeq) return; // 后发先至不覆盖
      const d = doc || {};
      const rows = (d.sections || []).reduce((n, sec) => n + ((sec.rows || []).filter(r => r.value).length), 0);
      // 文书行通用值：日期时间字段（入室/开始等）走详情口径，不直出 ISO 原始串
      d.sections = (d.sections || []).map(sec => Object.assign({}, sec, {
        rows: (sec.rows || []).map(r => Object.assign({}, r,
          { value: r.value ? fmt.fmtValueText(r.label, r.value) : r.value })) }));
      this.setData({ docLoading: false, doc: d, docEmpty: !!d.found && rows === 0,
        docMeta: '更新时间：' +
          (d.updatedAt ? fmt.fmtDateTime(d.updatedAt, '未记录') : '未记录') +
          (d.createdAt ? ' · 创建：' + fmt.fmtDateTime(d.createdAt, '') : '') });
    } catch (err) {
      if (seq !== this._docSeq) return;
      this.setData({ docLoading: false, docError: err.message || '文书加载失败' });
    }
  },
  async loadQuestionnaire() {
    const seq = (this._qSeq = (this._qSeq || 0) + 1);
    try {
      const q = await api.questionnaire(this.data.operId);
      if (seq !== this._qSeq) return;
      const rows = Object.keys(Q_LABELS)
        .filter(k => q && q[k] != null && q[k] !== '')
        .map(k => ({ label: Q_LABELS[k], value: fmt.fmtEmbeddedTime(String(q[k])) }));
      const patch = { questionnaire: q || {}, qRows: rows, qError: '',
        qStatusLabel: fmt.reviewStatusLabel(q && q.reviewStatus) || (rows.length ? '待审核' : '') };
      // 后台刷新不冲掉正在编辑的审核意见
      if (!this._qCommentDirty) patch.qComment = (q && (q.reviewComment || q.comment)) || '';
      this.setData(patch);
    } catch (e) { if (seq === this._qSeq) this.setData({ qError: e.message || '问卷加载失败' }); }
  },
  onQComment(e) { this._qCommentDirty = true; this.setData({ qComment: e.detail.value, qCommentInvalid: false }); },
  async reviewQuestionnaire(e) {
    if (this.data.qBusy) return;
    const status = e.currentTarget.dataset.status;
    if (status === 'need_more' && !this.data.qComment.trim()) {
      this.setData({ qCommentInvalid: true });
      wx.showToast({ title: '请填写需补充说明', icon: 'none', duration: 2500 }); return;
    }
    const qLenErr = fmt.lenError(this.data.qComment.trim(), 500, '审核意见');
    if (qLenErr) { this.setData({ qCommentInvalid: true });
      wx.showToast({ title: qLenErr, icon: 'none', duration: 2500 }); return; }
    this.setData({ qBusy: status });
    try {
      await api.reviewQuestionnaire(this.data.operId, status, this.data.qComment.trim());
      this._qCommentDirty = false;
      wx.showToast({ title: status === 'reviewed' ? '已审核通过' : '已退回补充' });
      this.loadQuestionnaire();
    } catch (err) { wx.showToast({ title: err.message || '审核失败', icon: 'none', duration: 2500 }); }
    this.setData({ qBusy: '' });
  },
  async loadPrep() {
    const seq = (this._prepSeq = (this._prepSeq || 0) + 1);
    try {
      const p = await api.prepPublish(this.data.operId);
      if (seq !== this._prepSeq) return;
      const cur = (p && p.current) || {};
      const history = ((p && p.history) || []).map(h => Object.assign({}, h, {
        versionText: fmt.versionLabel(h.version),
        publishedText: h.publishedAt ? fmt.fmtDateTime(h.publishedAt, '') : '',
        ackText: h.patientAckStatus === 'acknowledged'
          ? '患者已确认' + (h.patientAckAt ? ' ' + fmt.fmtDateTime(h.patientAckAt, '') : '') + '（未读 ' + fmt.fmtCount(h.unreadCount) + '）'
          : '患者尚未确认（未读 ' + (h.unreadCount == null ? '—' : fmt.fmtCount(h.unreadCount)) + '）',
        itemsText: (h.items || []).map(i => i.title).filter(Boolean).join('、')
      }));
      this.setData({ prep: p || {}, prepError: '', prepHistory: history,
        prepAckText: (p && p.version ? '当前' + fmt.versionLabel(p.version) + ' · ' : '') +
          (cur.patientAckStatus === 'acknowledged' || (p && p.patientAckAt)
            ? '患者已确认 ' + fmt.fmtDateTime(cur.patientAckAt || p.patientAckAt, '') + '（未读 ' + fmt.fmtCount(cur.unreadCount) + '）'
            : '患者尚未确认（未读 ' + (cur.unreadCount == null ? '—' : fmt.fmtCount(cur.unreadCount)) + '）') });
    } catch (e) { if (seq === this._prepSeq) this.setData({ prepError: e.message || '准备发布加载失败' }); }
  },
  onPrepItem(e) {
    const items = this.data.prepItems.slice();
    items[e.currentTarget.dataset.index][e.currentTarget.dataset.field] = e.detail.value;
    this.setData({ prepItems: items, prepTitleInvalid: false });
  },
  addPrepItem() { this.setData({ prepItems: this.data.prepItems.concat([{ title: '', detail: '' }]) }); },
  async publishPrep() {
    const items = this.data.prepItems.filter(i => i.title.trim())
      .map(i => ({ title: i.title.trim(), detail: i.detail.trim() }));
    if (this.data.prepBusy) return;
    if (!items.length) { this.setData({ prepTitleInvalid: true });
      wx.showToast({ title: '至少填写一条准备事项', icon: 'none', duration: 2500 }); return; }
    const prepLenErr = items.map(i => fmt.lenError(i.detail, 500, '事项说明')).filter(Boolean)[0] || '';
    if (prepLenErr) { wx.showToast({ title: prepLenErr, icon: 'none', duration: 2500 }); return; }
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
    const seq = (this._summarySeq = (this._summarySeq || 0) + 1);
    try {
      const s = await api.summaryDraft(this.data.operId);
      if (seq !== this._summarySeq) return;
      const patch = { summaryError: '',
        aiDraft: (s && s.aiDraft) || '', aiMode: (s && s.aiMode) || '', aiModel: (s && s.aiModel) || '',
        summaryMeta: s && s.savedBy ? '保存：' + s.savedBy + ' ' + fmt.fmtDateTime(s.savedAt, '') : '',
        summaryReview: s && s.reviewStatus ? fmt.reviewStatusLabel(s.reviewStatus) +
          (s.reviewedBy ? ' · ' + s.reviewedBy : '') : '' };
      // 后台刷新不冲掉未保存的草稿编辑
      if (!this._summaryDirty) patch.summary = (s && s.content) || '';
      this.setData(patch);
    } catch (e) { if (seq === this._summarySeq) this.setData({ summaryError: e.message || '摘要草稿加载失败' }); }
  },
  onSummaryInput(e) { this._summaryDirty = true; this.setData({ summary: e.detail.value, summaryInvalid: false }); },
  onReviewComment(e) { this.setData({ reviewComment: e.detail.value, reviewCommentInvalid: false }); },
  async generateSummary() {
    if (this.data.summaryBusy) return;
    this.setData({ summaryBusy: 'gen' });
    try {
      const s = await api.generateSummary(this.data.operId);
      this._summaryDirty = true;
      this.setData({ summary: (s && s.draft) || '', summarySources: ((s && s.sources) || []).map(src => Object.assign({}, src,
          { value: src.value ? fmt.fmtValueText(src.label, src.value) : src.value })),
        aiDraft: (s && s.aiDraft) || '', aiMode: (s && s.aiMode) || '', aiModel: (s && s.aiModel) || '',
        summaryDisclaimer: (s && s.disclaimer) || '草稿需医护审核后使用，不构成医疗结论。' });
      wx.showToast({ title: '草稿已生成' });
    } catch (e) { wx.showToast({ title: e.message || '生成失败', icon: 'none', duration: 2500 }); }
    this.setData({ summaryBusy: '' });
  },
  adoptAiDraft() {
    if (!this.data.aiDraft) return;
    this._summaryDirty = true;
    this.setData({ summary: this.data.aiDraft });
    wx.showToast({ title: '已填入编辑区，未自动保存', icon: 'none', duration: 2500 });
  },
  async saveSummary() {
    if (this.data.summaryBusy) return;
    if (!this.data.summary.trim()) { this.setData({ summaryInvalid: true });
      wx.showToast({ title: '草稿内容为空', icon: 'none', duration: 2500 }); return; }
    const sumLenErr = fmt.lenError(this.data.summary, 4000, '草稿正文');
    if (sumLenErr) { this.setData({ summaryInvalid: true });
      wx.showToast({ title: sumLenErr, icon: 'none', duration: 2500 }); return; }
    this.setData({ summaryBusy: 'save' });
    try {
      await api.saveSummary(this.data.operId, this.data.summary);
      this._summaryDirty = false;
      wx.showToast({ title: '已保存（待审核）', icon: 'none', duration: 2500 });
      this.loadSummary();
    } catch (e) { wx.showToast({ title: e.message || '保存失败', icon: 'none', duration: 2500 }); }
    this.setData({ summaryBusy: '' });
  },
  async reviewSummary(e) {
    if (this.data.summaryBusy) return;
    const result = e.currentTarget.dataset.result;
    if (result === 'returned' && !this.data.reviewComment.trim()) {
      this.setData({ reviewCommentInvalid: true });
      wx.showToast({ title: '请填写退回意见', icon: 'none', duration: 2500 }); return;
    }
    const revLenErr = fmt.lenError(this.data.reviewComment.trim(), 500, '审核意见');
    if (revLenErr) { this.setData({ reviewCommentInvalid: true });
      wx.showToast({ title: revLenErr, icon: 'none', duration: 2500 }); return; }
    this.setData({ summaryBusy: result });
    try {
      await api.reviewSummary(this.data.operId, result, this.data.reviewComment.trim());
      wx.showToast({ title: result === 'approved' ? '审核通过' : '已退回' });
      this.loadSummary();
    } catch (err) { wx.showToast({ title: err.message || '审核失败（未保存的草稿不可审核）', icon: 'none', duration: 2500 }); }
    this.setData({ summaryBusy: '' });
  },
  // ---- AI 术前核查要点：逐项展示 status，勾选仅本地确认，不保存 ----
  async genAiChecklist() {
    if (this.data.aiCheckBusy) return;
    this.setData({ aiCheckBusy: true, aiCheckError: '' });
    try {
      const r = (await api.aiPreopChecklist(this.data.operId)) || {};
      const items = (Array.isArray(r.items) ? r.items : []).map((it, i) => {
        const st = ai.statusInfo(it && it.status);
        return { key: (it && it.key) || ('item-' + i), label: (it && it.label) || '核查要点',
          detail: fmt.fmtEmbeddedTime((it && it.detail) || ''),
          source: fmt.fmtEmbeddedTime((it && it.source) || ''),
          statusLabel: st.label, tagClass: st.tagClass, checked: false };
      });
      const draft = (r.draftText || '').trim() ||
        items.map(it => it.label + (it.detail ? '：' + it.detail : '') + '（' + it.statusLabel + '）').join('\n');
      this.setData({ aiCheck: { title: r.title || '', modeLabel: ai.modeLabel(r.mode),
        modeClass: ai.modeTagClass(r.mode), model: r.mode === 'llm' ? (r.model || '') : '',
        note: fmt.fmtEmbeddedTime(r.note || ''), items, draft, checkedCount: 0 } });
      wx.showToast({ title: items.length || draft ? '核查要点已生成' : '未生成核查要点', icon: 'none', duration: 2000 });
    } catch (e) {
      // 失败保留已有要点与编辑内容
      this.setData({ aiCheckError: e.message || '生成失败，请重试' });
    }
    this.setData({ aiCheckBusy: false });
  },
  toggleAiCheckItem(e) {
    const check = this.data.aiCheck;
    const it = check && check.items[e.currentTarget.dataset.index];
    if (!it) return;
    it.checked = !it.checked;
    check.checkedCount = check.items.filter(x => x.checked).length;
    this.setData({ aiCheck: check });
  },
  onAiCheckDraft(e) { this.setData({ 'aiCheck.draft': e.detail.value }); },
  copyAiCheckDraft() { ai.copyText(this.data.aiCheck && this.data.aiCheck.draft, '核查要点已复制'); },
  // ---- AI 访视记录整理：输入文本 -> 结构化条目 + 草稿，可复制/填入访视记录 ----
  onAiVisitInput(e) { this.setData({ aiVisitInput: e.detail.value, aiVisitInvalid: false }); },
  async genAiVisit() {
    if (this.data.aiVisitBusy) return;
    const text = this.data.aiVisitInput.trim();
    if (!text) { this.setData({ aiVisitInvalid: true });
      wx.showToast({ title: '请先输入访视记录文本', icon: 'none', duration: 2500 }); return; }
    const lenErr = fmt.lenError(text, 4000, '访视记录文本');
    if (lenErr) { this.setData({ aiVisitInvalid: true });
      wx.showToast({ title: lenErr, icon: 'none', duration: 2500 }); return; }
    this.setData({ aiVisitBusy: true, aiVisitError: '' });
    try {
      const r = (await api.aiVisitStructure(this.data.operId, text)) || {};
      const entries = (Array.isArray(r.entries) ? r.entries : []).map(en => ({
        label: (en && en.label) || '条目', value: ai.valueText(en && en.value) }));
      const draft = (r.draftText || '').trim() ||
        entries.map(en => en.label + '：' + en.value).join('\n');
      this.setData({ aiVisit: { modeLabel: ai.modeLabel(r.mode), modeClass: ai.modeTagClass(r.mode),
        model: r.mode === 'llm' ? (r.model || '') : '',
        note: fmt.fmtEmbeddedTime(r.note || ''), entries, draft } });
      wx.showToast({ title: entries.length || draft ? '访视记录已整理' : '未整理出条目', icon: 'none', duration: 2000 });
    } catch (e) {
      this.setData({ aiVisitError: e.message || '整理失败，请重试' });
    }
    this.setData({ aiVisitBusy: false });
  },
  onAiVisitDraft(e) { this.setData({ 'aiVisit.draft': e.detail.value }); },
  copyAiVisitDraft() { ai.copyText(this.data.aiVisit && this.data.aiVisit.draft, '整理结果已复制'); },
  fillVisitDraft() {
    const text = ((this.data.aiVisit && this.data.aiVisit.draft) || '').trim();
    if (!text) { wx.showToast({ title: '暂无整理结果可填入', icon: 'none', duration: 2500 }); return; }
    // 与后端访视记录 note 上限（1000 字）对齐
    const lenErr = fmt.lenError(text, 1000, '访视记录');
    if (lenErr) { wx.showToast({ title: lenErr + '，请删减后再填入', icon: 'none', duration: 3000 }); return; }
    ai.setPendingVisitDraft(this.data.operId, text);
    wx.navigateTo({ url: '/pages/visits/index',
      fail: () => { ai.clearPendingVisitDraft();
        wx.showToast({ title: '打开访视页失败，整理结果仍保留在本页', icon: 'none', duration: 3000 }); } });
  }
});
