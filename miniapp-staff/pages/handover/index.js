const api = require('../../utils/api');
const fmt = require('../../utils/format');
const ai = require('../../utils/ai');
const BOXES = [{ key: 'in', label: '收到的' }, { key: 'out', label: '我发出的' }, { key: 'all', label: '全部' }];
Page({
  data: { loading: true, error: '', list: [], boxes: BOXES, box: 'in', pendingInCount: null,
    onlyUnconfirmed: false, shownList: [], showForm: false, form: { toStaff: '', toStaffId: '', shiftDate: fmt.todayStr(), shiftDateText: fmt.fmtDate(fmt.todayStr()), note: '' },
    items: [{ title: '', detail: '', priority: 'normal' }], creating: false, invalid: {},
    aiDraft: null, aiBusy: false, aiError: '' },
  onLoad(o) { if (o) this.setData({ box: o.box || this.data.box, onlyUnconfirmed: o.unconfirmed === '1' }); },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  setBox(e) { this.setData({ box: e.currentTarget.dataset.key }); this.load(); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    const box = this.data.box;
    // 同交接箱返回时保留旧数据后台刷新；换箱整页加载
    const hasOld = this._loadedBox === box && this.data.list.length > 0;
    this.setData({ loading: !hasOld, error: '' });
    try {
      const data = await api.handovers(box);
      if (seq !== this._seq) return; // 后发先至不覆盖
      const list = ((data && data.list) || []).map(h => {
        const items = (h.items || []).map(it => Object.assign({}, it, {
          confirmed: !!(it.confirmedBy || it.confirmedAt), busy: false }));
        return Object.assign({}, h, { items, timeText: fmt.fmtTime(h.createdAt),
          avatarText: fmt.firstChar(h.fromStaff, '交'),
          shiftDateText: fmt.fmtDate(h.shiftDate, '未记录'),
          confirmedCount: items.filter(i => i.confirmed).length,
          done: h.status === 'confirmed' });
      });
      this._loadedBox = box;
      this.setData({ loading: false, list,
        pendingInCount: data && data.pendingInCount != null ? data.pendingInCount : null,
        shownList: this.data.onlyUnconfirmed ? list.filter(h => !h.done) : list });
    } catch (e) {
      if (seq !== this._seq) return;
      if (hasOld) { this.setData({ loading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ loading: false, error: e.message || '加载失败' });
    }
  },
  toggleUnconfirmed() {
    const onlyUnconfirmed = !this.data.onlyUnconfirmed;
    this.setData({ onlyUnconfirmed,
      shownList: onlyUnconfirmed ? this.data.list.filter(h => !h.done) : this.data.list });
  },
  toggleForm() { this.setData({ showForm: !this.data.showForm }); },
  onForm(e) { this.setData({ ['form.' + e.currentTarget.dataset.field]: e.detail.value, invalid: {} }); },
  onShiftDate(e) { this.setData({ 'form.shiftDate': e.detail.value, 'form.shiftDateText': fmt.fmtDate(e.detail.value) }); },
  onItem(e) {
    const items = this.data.items.slice();
    items[e.currentTarget.dataset.index][e.currentTarget.dataset.field] = e.detail.value;
    this.setData({ items, invalid: {} });
  },
  togglePriority(e) {
    const items = this.data.items.slice();
    const it = items[e.currentTarget.dataset.index];
    it.priority = it.priority === 'high' ? 'normal' : 'high';
    this.setData({ items });
  },
  addItem() { this.setData({ items: this.data.items.concat([{ title: '', detail: '', priority: 'normal' }]) }); },
  removeItem(e) {
    if (this.data.items.length <= 1) return;
    const items = this.data.items.slice();
    items.splice(e.currentTarget.dataset.index, 1);
    this.setData({ items });
  },
  async create() {
    if (this.data.creating) return;
    const f = this.data.form;
    const items = this.data.items.filter(i => i.title.trim())
      .map(i => ({ title: i.title.trim(), detail: i.detail.trim(), priority: i.priority }));
    if (!f.toStaff.trim()) { this.setData({ invalid: { toStaff: true } });
      wx.showToast({ title: '请填写接收人', icon: 'none', duration: 2500 }); return; }
    if (!items.length) { this.setData({ invalid: { itemTitle: true } });
      wx.showToast({ title: '至少填写一条交接事项', icon: 'none', duration: 2500 }); return; }
    const lenErr = fmt.lenError(f.note.trim(), 1000, '整单备注') ||
      items.map(i => fmt.lenError(i.detail, 500, '事项说明')).filter(Boolean)[0] || '';
    if (lenErr) { wx.showToast({ title: lenErr, icon: 'none', duration: 2500 }); return; }
    this.setData({ creating: true });
    try {
      await api.createHandover({ toStaff: f.toStaff.trim(), toStaffId: f.toStaffId.trim() || undefined,
        shiftDate: f.shiftDate, note: f.note.trim() || undefined, items });
      wx.showToast({ title: '交接已发出' });
      this._aiFilledNote = '';
      this.setData({ showForm: false, items: [{ title: '', detail: '', priority: 'normal' }],
        form: { toStaff: '', toStaffId: '', shiftDate: fmt.todayStr(), shiftDateText: fmt.fmtDate(fmt.todayStr()), note: '' }, box: 'out' });
      this.load();
    } catch (e) { wx.showToast({ title: e.message || '创建失败', icon: 'none', duration: 2500 }); }
    this.setData({ creating: false });
  },
  async confirmItem(e) {
    const h = this.data.list.find(x => x.id === e.currentTarget.dataset.id) || this.data.list[e.currentTarget.dataset.hindex];
    const idx = e.currentTarget.dataset.index;
    const it = h && h.items[idx];
    if (!it || it.confirmed || it.busy) return;
    it.busy = true; this.setData({ list: this.data.list, shownList: this.data.shownList });
    try { await api.confirmHandoverItem(h.id, idx); wx.showToast({ title: '已逐项确认' }); }
    catch (err) { wx.showToast({ title: err.message || '确认失败（仅接收人可确认）', icon: 'none', duration: 2500 }); }
    this.load();
  },
  async confirmAll(e) {
    const h = this.data.list.find(x => x.id === e.currentTarget.dataset.id) || this.data.list[e.currentTarget.dataset.index];
    if (!h || h.busy) return;
    h.busy = true; this.setData({ list: this.data.list, shownList: this.data.shownList });
    try { await api.confirmHandover(h.id); wx.showToast({ title: '整单已确认接收' }); }
    catch (err) { wx.showToast({ title: err.message || '确认失败（仅接收人可确认）', icon: 'none', duration: 2500 }); }
    this.load();
  },
  // ---- AI 交接草稿：生成后填入创建表单整单备注，可编辑，不自动发出 ----
  async genAiHandover() {
    if (this.data.aiBusy) return;
    this.setData({ aiBusy: true, aiError: '' });
    try {
      const r = (await api.aiHandoverDraft()) || {};
      const draft = (r.draftText || '').trim();
      this.setData({ aiDraft: { modeLabel: ai.modeLabel(r.mode), modeClass: ai.modeTagClass(r.mode),
        model: r.mode === 'llm' ? (r.model || '') : '',
        note: fmt.fmtEmbeddedTime(r.note || ''), counts: ai.countsRows(r.counts), draft } });
      if (draft) this.fillAiHandover(true);
      else wx.showToast({ title: '未生成交接草稿', icon: 'none', duration: 2500 });
    } catch (e) {
      this.setData({ aiError: e.message || '生成失败，请重试' });
    }
    this.setData({ aiBusy: false });
  },
  onAiDraft(e) { this.setData({ 'aiDraft.draft': e.detail.value }); },
  copyAiDraft() { ai.copyText(this.data.aiDraft && this.data.aiDraft.draft, '交接草稿已复制'); },
  fillAiHandoverTap() { this.fillAiHandover(false); },
  fillAiHandover(silent) {
    const draft = ((this.data.aiDraft && this.data.aiDraft.draft) || '').trim();
    if (!draft) { if (!silent) wx.showToast({ title: '暂无草稿可填入', icon: 'none', duration: 2500 }); return; }
    const cur = this.data.form.note.trim();
    // 重新生成时替换上次自动填入的草稿段，不重复追加；人工另写的内容保留
    const prev = this._aiFilledNote || '';
    let note;
    if (!cur || cur === draft) note = draft;
    else if (cur.includes(draft)) note = cur;
    else if (prev && cur.includes(prev)) note = cur.replace(prev, draft);
    else note = cur + '\n' + draft;
    // 按合并后整单备注校验（后端上限 1000 字），不只校验草稿本身
    const lenErr = fmt.lenError(note, 1000, '整单备注');
    if (lenErr) {
      wx.showToast({ title: lenErr + '，请在草稿区删减后再填入', icon: 'none', duration: 3000 });
      return;
    }
    this._aiFilledNote = draft;
    this.setData({ showForm: true, 'form.note': note });
    wx.showToast({ title: '草稿已填入整单备注，未发出', icon: 'none', duration: 2500 });
  }
});
