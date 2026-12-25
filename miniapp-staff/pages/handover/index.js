const api = require('../../utils/api');
const fmt = require('../../utils/format');
const BOXES = [{ key: 'in', label: '收到的' }, { key: 'out', label: '我发出的' }, { key: 'all', label: '全部' }];
Page({
  data: { loading: true, error: '', list: [], boxes: BOXES, box: 'in', pendingInCount: 0,
    onlyUnconfirmed: false, shownList: [], showForm: false, form: { toStaff: '', toStaffId: '', shiftDate: fmt.todayStr(), note: '' },
    items: [{ title: '', detail: '', priority: 'normal' }], creating: false },
  onLoad(o) { if (o) this.setData({ box: o.box || this.data.box, onlyUnconfirmed: o.unconfirmed === '1' }); },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  setBox(e) { this.setData({ box: e.currentTarget.dataset.key }); this.load(); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.handovers(this.data.box);
      const list = ((data && data.list) || []).map(h => {
        const items = (h.items || []).map(it => Object.assign({}, it, {
          confirmed: !!(it.confirmedBy || it.confirmedAt), busy: false }));
        return Object.assign({}, h, { items, timeText: fmt.fmtTime(h.createdAt),
          confirmedCount: items.filter(i => i.confirmed).length,
          done: h.status === 'confirmed' });
      });
      this.setData({ loading: false, list, pendingInCount: (data && data.pendingInCount) || 0,
        shownList: this.data.onlyUnconfirmed ? list.filter(h => !h.done) : list });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  toggleUnconfirmed() {
    const onlyUnconfirmed = !this.data.onlyUnconfirmed;
    this.setData({ onlyUnconfirmed,
      shownList: onlyUnconfirmed ? this.data.list.filter(h => !h.done) : this.data.list });
  },
  toggleForm() { this.setData({ showForm: !this.data.showForm }); },
  onForm(e) { this.setData({ ['form.' + e.currentTarget.dataset.field]: e.detail.value }); },
  onShiftDate(e) { this.setData({ 'form.shiftDate': e.detail.value }); },
  onItem(e) {
    const items = this.data.items.slice();
    items[e.currentTarget.dataset.index][e.currentTarget.dataset.field] = e.detail.value;
    this.setData({ items });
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
    if (!f.toStaff.trim()) { wx.showToast({ title: '请填写接收人', icon: 'none', duration: 2500 }); return; }
    if (!items.length) { wx.showToast({ title: '至少填写一条交接事项', icon: 'none', duration: 2500 }); return; }
    this.setData({ creating: true });
    try {
      await api.createHandover({ toStaff: f.toStaff.trim(), toStaffId: f.toStaffId.trim() || undefined,
        shiftDate: f.shiftDate, note: f.note.trim() || undefined, items });
      wx.showToast({ title: '交接已发出' });
      this.setData({ showForm: false, items: [{ title: '', detail: '', priority: 'normal' }],
        form: { toStaff: '', toStaffId: '', shiftDate: fmt.todayStr(), note: '' }, box: 'out' });
      this.load();
    } catch (e) { wx.showToast({ title: e.message || '创建失败', icon: 'none', duration: 2500 }); }
    this.setData({ creating: false });
  },
  async confirmItem(e) {
    const h = this.data.list.find(x => x.id === e.currentTarget.dataset.id) || this.data.list[e.currentTarget.dataset.hindex];
    const idx = e.currentTarget.dataset.index;
    const it = h && h.items[idx];
    if (!it || it.confirmed || it.busy) return;
    it.busy = true; this.setData({ list: this.data.list });
    try { await api.confirmHandoverItem(h.id, idx); wx.showToast({ title: '已逐项确认' }); }
    catch (err) { wx.showToast({ title: err.message || '确认失败（仅接收人可确认）', icon: 'none', duration: 2500 }); }
    this.load();
  },
  async confirmAll(e) {
    const h = this.data.list.find(x => x.id === e.currentTarget.dataset.id) || this.data.list[e.currentTarget.dataset.index];
    if (!h || h.busy) return;
    h.busy = true; this.setData({ list: this.data.list });
    try { await api.confirmHandover(h.id); wx.showToast({ title: '整单已确认接收' }); }
    catch (err) { wx.showToast({ title: err.message || '确认失败（仅接收人可确认）', icon: 'none', duration: 2500 }); }
    this.load();
  }
});
