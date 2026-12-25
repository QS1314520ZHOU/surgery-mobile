const api = require('../../utils/api');
const fmt = require('../../utils/format');
const FILTERS = [{ key: 'all', label: '全部' }, { key: 'pending', label: '待访视' }, { key: 'done', label: '已完成' }];
Page({
  data: { loading: true, error: '', list: [], filters: FILTERS, filter: 'all',
    pendingCount: 0, surveyPendingCount: 0, notes: {}, selected: {}, batchBusy: false, assigneeFilter: '全部负责人', assignees: ['全部负责人'], shownList: [] },
  onLoad(o) { if (o && o.filter) this.setData({ filter: o.filter }); },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  setFilter(e) { this.setData({ filter: e.currentTarget.dataset.key }); this.load(); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.visits(this.data.filter);
      const list = ((data && data.list) || []).map(v => Object.assign({}, v, {
        timeText: fmt.fmtTime(v.planTime),
        sex: fmt.sexLabel(v.sex),
        done: v.visitStatus === 'done',
        surveyText: v.survey ? ['疼痛 ' + fmt.orDash(v.survey.pain), '恶心 ' + fmt.orDash(v.survey.nausea),
          '活动 ' + fmt.orDash(v.survey.activity), '睡眠 ' + fmt.orDash(v.survey.sleep)].join(' · ') : ''
      }));
      const assignees = ['全部负责人', '未分配'].concat(Array.from(new Set(list.map(v => v.assignee).filter(Boolean))));
      this.setData({ loading: false, list, assignees,
        pendingCount: (data && data.pendingCount) || 0,
        surveyPendingCount: (data && data.surveyPendingCount) || 0 });
      this.applyAssignee();
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  setAssignee(e) { this.setData({ assigneeFilter: e.currentTarget.dataset.name }); this.applyAssignee(); },
  applyAssignee() {
    const f = this.data.assigneeFilter;
    const shownList = f === '全部负责人' ? this.data.list
      : f === '未分配' ? this.data.list.filter(v => !v.assignee)
      : this.data.list.filter(v => v.assignee === f);
    this.setData({ shownList });
  },
  onNote(e) {
    const notes = Object.assign({}, this.data.notes);
    notes[e.currentTarget.dataset.operId] = e.detail.value;
    this.setData({ notes });
  },
  async act(e) {
    const { index, action } = e.currentTarget.dataset;
    const v = this.data.list.find(x => x.operId === e.currentTarget.dataset.operId) || this.data.list[index];
    if (!v || v.busy) return;
    v.busy = true; this.setData({ list: this.data.list });
    try {
      if (action === 'assign') { await api.assignVisit(v.operId); wx.showToast({ title: '已分配给我' }); }
      else {
        const note = (this.data.notes[v.operId] != null ? this.data.notes[v.operId] : (v.visitNote || '')).trim();
        await api.recordVisit(v.operId, note, action === 'done' ? 'done' : 'pending');
        wx.showToast({ title: action === 'done' ? '访视已完成' : '已退回待访视' });
      }
    } catch (err) { wx.showToast({ title: err.message || '操作失败', icon: 'none', duration: 2500 }); }
    this.load();
  },
  toggleSelect(e) {
    const selected = Object.assign({}, this.data.selected);
    const id = e.currentTarget.dataset.operId;
    if (selected[id]) delete selected[id]; else selected[id] = true;
    this.setData({ selected, selectedCount: Object.keys(selected).length });
  },
  async batchAssign() {
    const operIds = Object.keys(this.data.selected);
    if (!operIds.length || this.data.batchBusy) return;
    this.setData({ batchBusy: true });
    try {
      const r = await api.batchAssignVisits(operIds);
      wx.showToast({ title: '已分配 ' + ((r && r.assigned) || 0) + ' 台' + (r && r.skipped ? '，跳过 ' + r.skipped : ''), icon: 'none', duration: 2500 });
      this.setData({ selected: {}, selectedCount: 0 });
    } catch (err) { wx.showToast({ title: err.message || '批量分配失败', icon: 'none', duration: 2500 }); }
    this.setData({ batchBusy: false });
    this.load();
  },
  openPatient(e) {
    const operId = e.currentTarget.dataset.operId;
    if (operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(operId) });
  }
});
