const api = require('../../utils/api');
const fmt = require('../../utils/format');
const STAGES = [{ key: 'preop', label: '术前' }, { key: 'day', label: '手术当天' }, { key: 'postop', label: '术后' }];
const ENTRY_FILTERS = [
  { key: 'all', label: '全部' }, { key: 'pending', label: '待审核' },
  { key: 'approved', label: '已审核' }, { key: 'returned', label: '已退回' }
];
const AI_ENTRIES = [
  { key: 'checklist', title: '术前核查要点', desc: '在患者详情页生成，逐项本地确认', url: '/pages/patients/index', tab: true, ico: '✓', tone: 'g' },
  { key: 'handover', title: '交接草稿', desc: '在交接班页生成，填入表单后人工发出', url: '/pages/handover/index', tab: false, ico: '↔', tone: 'a' },
  { key: 'consult', title: '咨询回复草稿', desc: '在咨询留言页逐条生成，编辑后手动发送', url: '/pages/consult/index', tab: false, ico: '✉', tone: 'b' },
  { key: 'quality', title: '质控分析草稿', desc: '在质控统计页按周期生成，可复制', url: '/pages/quality/index', tab: false, ico: '◎', tone: 'p' },
  { key: 'visit', title: '访视记录整理', desc: '在患者详情页整理，可填入访视记录', url: '/pages/patients/index', tab: true, ico: '✎', tone: 'g' },
  { key: 'schedule', title: '排班冲突解释', desc: '在排班页按日期生成，人工核对为准', url: '/pages/schedule/index', tab: true, ico: '▦', tone: 'b' }
];
Page({
  data: { aiEntries: AI_ENTRIES, q: '', searching: false, searchError: '', results: [], searched: false,
    stages: STAGES, entryFilters: ENTRY_FILTERS, entryFilter: 'all',
    entries: [], entriesLoading: true, entriesError: '', comments: {},
    showForm: false, form: { title: '', body: '', stage: 'preop', source: '' }, creating: false, invalid: {}, commentInvalidId: '' },
  onShow() { if (api.ensureLogin()) this.loadEntries(); },
  goAiEntry(e) {
    const entry = AI_ENTRIES.find(x => x.key === e.currentTarget.dataset.key);
    if (!entry) return;
    const fail = () => wx.showToast({ title: '打开页面失败，请返回后重试', icon: 'none', duration: 2500 });
    if (entry.tab) wx.switchTab({ url: entry.url, fail });
    else wx.navigateTo({ url: entry.url, fail });
  },
  onPullDownRefresh() { this.loadEntries().then(() => wx.stopPullDownRefresh()); },
  onQ(e) { this.setData({ q: e.detail.value }); },
  async search() {
    if (this.data.searching) return;
    const q = this.data.q.trim();
    if (!q) { wx.showToast({ title: '请输入检索关键词', icon: 'none', duration: 2500 }); return; }
    const seq = (this._searchSeq = (this._searchSeq || 0) + 1);
    // 保留旧结果后台刷新，不整页闪 loading
    this.setData({ searching: true, searchError: '', searched: true });
    try {
      const data = await api.knowledgeSearch(q);
      if (seq !== this._searchSeq) return; // 后发先至不覆盖
      const results = ((data && data.list) || []).map(r => Object.assign({}, r, {
        stageText: fmt.stageLabel(r.stage),
        versionText: fmt.versionLabel(r.version),
        reviewText: r.reviewStatus ? fmt.reviewStatusLabel(r.reviewStatus) : (r.reviewed ? '已审核' : '待院方审核')
      }));
      this.setData({ searching: false, results });
    } catch (e) {
      if (seq !== this._searchSeq) return;
      this.setData({ searching: false, searchError: e.message || '检索失败' });
    }
  },
  setEntryFilter(e) { this.setData({ entryFilter: e.currentTarget.dataset.key }); this.loadEntries(); },
  async loadEntries() {
    const seq = (this._entriesSeq = (this._entriesSeq || 0) + 1);
    const filter = this.data.entryFilter;
    // 同筛选返回时保留旧数据后台刷新；换筛选整页加载
    const hasOld = this._loadedFilter === filter && this.data.entries.length > 0;
    this.setData({ entriesLoading: !hasOld, entriesError: '' });
    try {
      const data = await api.knowledgeEntries(filter);
      if (seq !== this._entriesSeq) return; // 后发先至不覆盖
      const entries = ((data && data.list) || []).map(en => Object.assign({}, en, {
        stageText: fmt.stageLabel(en.stage),
        statusText: fmt.reviewStatusLabel(en.reviewStatus || en.status) || '待审核',
        builtin: !!(en.builtin || en.seed || en.readonly),
        reviewCommentText: en.reviewComment || en.comment || '',
        versionText: fmt.versionLabel(en.version),
        updatedText: en.updatedAt ? fmt.fmtTime(en.updatedAt, '') : (en.createdAt ? fmt.fmtTime(en.createdAt, '') : '')
      }));
      this._loadedFilter = filter;
      this.setData({ entriesLoading: false, entries });
    } catch (e) {
      if (seq !== this._entriesSeq) return;
      if (hasOld) { this.setData({ entriesLoading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ entriesLoading: false, entriesError: e.message || '知识条目加载失败' });
    }
  },
  toggleForm() { this.setData({ showForm: !this.data.showForm }); },
  onForm(e) { this.setData({ ['form.' + e.currentTarget.dataset.field]: e.detail.value, invalid: {} }); },
  setStage(e) { this.setData({ 'form.stage': e.currentTarget.dataset.key }); },
  async createEntry() {
    if (this.data.creating) return;
    const f = this.data.form;
    if (!f.title.trim() || !f.body.trim()) {
      this.setData({ invalid: { title: !f.title.trim(), body: !f.body.trim() } });
      wx.showToast({ title: '标题与正文必填', icon: 'none', duration: 2500 }); return;
    }
    const lenErr = fmt.lenError(f.body.trim(), 4000, '正文');
    if (lenErr) { this.setData({ invalid: { body: true } });
      wx.showToast({ title: lenErr, icon: 'none', duration: 2500 }); return; }
    this.setData({ creating: true });
    try {
      await api.createKnowledgeEntry({ title: f.title.trim(), body: f.body.trim(),
        stage: f.stage, source: f.source.trim() || undefined });
      wx.showToast({ title: '已提交，待审核' });
      this.setData({ showForm: false, form: { title: '', body: '', stage: 'preop', source: '' }, entryFilter: 'pending' });
      this.loadEntries();
    } catch (e) { wx.showToast({ title: e.message || '新建失败', icon: 'none', duration: 2500 }); }
    this.setData({ creating: false });
  },
  onComment(e) {
    const id = e.currentTarget.dataset.id;
    const val = e.detail.value || '';
    const comments = Object.assign({}, this.data.comments);
    comments[id] = val;
    // WXML 不支持 comments[item.id]，长度挂在条目上渲染
    const entries = this.data.entries.map(en =>
      en.id === id ? Object.assign({}, en, { commentLen: val.length }) : en);
    this.setData({ comments, entries, commentInvalidId: '' });
  },
  async reviewEntry(e) {
    const { index, result } = e.currentTarget.dataset;
    const en = this.data.entries[index];
    if (!en || en.busy) return;
    const comment = ((this.data.comments[en.id]) || '').trim();
    if (result === 'returned' && !comment) {
      this.setData({ commentInvalidId: en.id });
      wx.showToast({ title: '请填写退回意见', icon: 'none', duration: 2500 }); return;
    }
    const commentErr = fmt.lenError(comment, 500, '审核意见');
    if (commentErr) { this.setData({ commentInvalidId: en.id });
      wx.showToast({ title: commentErr, icon: 'none', duration: 2500 }); return; }
    en.busy = true; this.setData({ entries: this.data.entries });
    try {
      await api.reviewKnowledgeEntry(en.id, result, comment || undefined);
      wx.showToast({ title: result === 'approved' ? '审核通过' : '已退回' });
    } catch (err) { wx.showToast({ title: err.message || '审核失败', icon: 'none', duration: 2500 }); }
    this.loadEntries();
  }
});
