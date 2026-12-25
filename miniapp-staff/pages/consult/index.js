const api = require('../../utils/api');
const fmt = require('../../utils/format');
const ai = require('../../utils/ai');
const FILTERS = [{ key: 'all', label: '全部' }, { key: 'pending', label: '待回复' }, { key: 'replied', label: '已回复' }, { key: 'transferred', label: '已转人工' }, { key: 'resolved', label: '转人工已办结' }];
Page({
  data: { loading: true, error: '', list: [], filters: FILTERS, filter: 'all',
    pendingCount: 0, transferredCount: 0, disclaimer: '', replies: {}, transferNotes: {}, replyInvalidId: '' },
  onLoad(o) { if (o && o.filter) this.setData({ filter: o.filter }); },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  setFilter(e) { this.setData({ filter: e.currentTarget.dataset.key }); this.load(); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    const filter = this.data.filter;
    // 同筛选返回时保留旧数据后台刷新；换筛选整页加载
    const hasOld = this._loadedFilter === filter && this.data.list.length > 0;
    this.setData({ loading: !hasOld, error: '' });
    try {
      const data = await api.consultMessages(filter);
      if (seq !== this._seq) return; // 后发先至不覆盖
      const prevById = {};
      this.data.list.forEach(m => { prevById[m.id] = m; });
      const list = ((data && data.list) || []).map(m => Object.assign({}, m, {
        replyValue: this.data.replies[m.id] || '',
        replyLen: (this.data.replies[m.id] || '').length,
        aiModeLabel: (prevById[m.id] || {}).aiModeLabel || '',
        aiModeClass: (prevById[m.id] || {}).aiModeClass || 'grey',
        aiModel: (prevById[m.id] || {}).aiModel || '',
        aiNote: (prevById[m.id] || {}).aiNote || '',
        aiQuestionSummary: (prevById[m.id] || {}).aiQuestionSummary || '',
        timeText: fmt.fmtTime(m.createdAt), replied: m.status === 'replied' || !!m.reply,
        nameText: m.patientNameMasked || m.patientName || '患者',
        avatarText: fmt.firstChar(m.patientNameMasked || m.patientName),
        contentText: m.content || m.message || m.question || '',
        transferStatus: m.transferStatus || 'none',
        transferLabel: m.transferStatus === 'transferred' ? '已转人工'
          : m.transferStatus === 'resolved' ? '转人工已办结' : '',
        transferText: m.transferStatus === 'transferred'
          ? '已转人工' + (m.transferredBy ? ' · ' + m.transferredBy : '') +
            (m.transferredAt ? ' · ' + fmt.fmtTime(m.transferredAt) : '') +
            (m.transferNote ? ' · ' + m.transferNote : '')
          : m.transferStatus === 'resolved'
            ? '转人工已办结' + (m.transferResolvedBy ? ' · ' + m.transferResolvedBy : '') +
              (m.transferResolvedAt ? ' · ' + fmt.fmtTime(m.transferResolvedAt) : '') +
              (m.transferResolveNote ? ' · ' + m.transferResolveNote : '')
            : ''
      }));
      this.setData({ loading: false, list,
        pendingCount: data && data.pendingCount != null ? data.pendingCount
          : list.filter(m => !m.replied).length,
        transferredCount: data && data.transferredCount != null ? data.transferredCount
          : list.filter(m => m.transferStatus === 'transferred').length,
        disclaimer: (data && data.disclaimer) || '' });
      this._loadedFilter = filter;
    } catch (e) {
      if (seq !== this._seq) return;
      if (hasOld) { this.setData({ loading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ loading: false, error: e.message || '加载失败' });
    }
  },
  onReply(e) {
    const id = e.currentTarget.dataset.id;
    const val = e.detail.value || '';
    const replies = Object.assign({}, this.data.replies);
    replies[id] = val;
    const list = this.data.list.map(m =>
      m.id === id ? Object.assign({}, m, { replyLen: val.length, replyValue: val }) : m);
    this.setData({ replies, list, replyInvalidId: '' });
  },
  async reply(e) {
    const m = this.data.list[e.currentTarget.dataset.index];
    if (!m || m.busy) return;
    const text = ((this.data.replies[m.id]) || '').trim();
    if (!text) { this.setData({ replyInvalidId: m.id });
      wx.showToast({ title: '请填写回复内容', icon: 'none', duration: 2500 }); return; }
    const lenErr = fmt.lenError(text, 1000, '回复内容');
    if (lenErr) { this.setData({ replyInvalidId: m.id });
      wx.showToast({ title: lenErr, icon: 'none', duration: 2500 }); return; }
    m.busy = true; this.setData({ list: this.data.list });
    try { await api.replyConsult(m.id, text); wx.showToast({ title: '已回复' }); }
    catch (err) { wx.showToast({ title: err.message || '回复失败', icon: 'none', duration: 2500 }); }
    this.load();
  },
  onTransferNote(e) {
    const id = e.currentTarget.dataset.id;
    const val = e.detail.value || '';
    const notes = Object.assign({}, this.data.transferNotes);
    notes[id] = val;
    const list = this.data.list.map(m =>
      m.id === id ? Object.assign({}, m, { transferLen: val.length }) : m);
    this.setData({ transferNotes: notes, list });
  },
  async transferAct(e) {
    const m = this.data.list[e.currentTarget.dataset.index];
    const action = e.currentTarget.dataset.action;
    if (!m || m.busy) return;
    const note = ((this.data.transferNotes[m.id]) || '').trim();
    const noteErr = fmt.lenError(note, 500, '转人工 / 办结说明');
    if (noteErr) { wx.showToast({ title: noteErr, icon: 'none', duration: 2500 }); return; }
    m.busy = true; this.setData({ list: this.data.list });
    try {
      if (action === 'transfer') await api.transferConsult(m.id, note);
      else await api.resolveConsult(m.id, note);
      wx.showToast({ title: action === 'transfer' ? '已转人工' : '已办结' });
    } catch (err) { wx.showToast({ title: err.message || '操作失败', icon: 'none', duration: 2500 }); }
    this.load();
  },
  // ---- AI 回复草稿：填入回复框可编辑，人工确认后手动发送，不自动发送 ----
  async genAiReply(e) {
    let m = this.data.list[e.currentTarget.dataset.index];
    if (!m || m.busy || m.aiBusy) return;
    m.aiBusy = true; m.aiError = ''; this.setData({ list: this.data.list });
    try {
      const r = (await api.aiConsultReplyDraft(m.id)) || {};
      const cur = this.data.list.find(x => x.id === m.id);
      if (cur && cur !== m) { cur.aiBusy = true; m = cur; }
      const draft = (r.draftText || '').trim();
      m.aiModeLabel = ai.modeLabel(r.mode); m.aiModeClass = ai.modeTagClass(r.mode);
      m.aiModel = r.mode === 'llm' ? (r.model || '') : '';
      m.aiNote = fmt.fmtEmbeddedTime(r.note || '');
      m.aiQuestionSummary = fmt.fmtEmbeddedTime(r.questionSummary || '');
      if (draft) {
        const replies = Object.assign({}, this.data.replies); replies[m.id] = draft;
        m.replyValue = draft; m.replyLen = draft.length;
        this.setData({ replies, list: this.data.list, replyInvalidId: '' });
        wx.showToast({ title: draft.length > 1000
          ? '草稿已填入，超过1000字请删减后发送' : '草稿已填入回复框，未发送',
          icon: 'none', duration: 2500 });
      } else {
        m.aiError = '未生成回复草稿，请人工填写回复。';
        this.setData({ list: this.data.list });
      }
    } catch (err) {
      const cur = this.data.list.find(x => x.id === m.id);
      if (cur) m = cur;
      m.aiError = err.message || '草稿生成失败，请重试';
      this.setData({ list: this.data.list });
    }
    m.aiBusy = false; this.setData({ list: this.data.list });
  },
  openPatient(e) {
    const operId = e.currentTarget.dataset.operId;
    if (operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(operId) });
  }
});
