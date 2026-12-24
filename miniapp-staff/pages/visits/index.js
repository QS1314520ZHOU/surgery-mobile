const api = require('../../utils/api');
const fmt = require('../../utils/format');
const FILTERS = [{ key: 'all', label: '全部' }, { key: 'pending', label: '待访视' }, { key: 'done', label: '已完成' }];
Page({
  data: { loading: true, error: '', list: [], filters: FILTERS, filter: 'all',
    pendingCount: 0, surveyPendingCount: 0, notes: {} },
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
      this.setData({ loading: false, list,
        pendingCount: (data && data.pendingCount) || 0,
        surveyPendingCount: (data && data.surveyPendingCount) || 0 });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  onNote(e) {
    const notes = Object.assign({}, this.data.notes);
    notes[e.currentTarget.dataset.operId] = e.detail.value;
    this.setData({ notes });
  },
  async act(e) {
    const { index, action } = e.currentTarget.dataset;
    const v = this.data.list[index];
    if (!v || v.busy) return;
    v.busy = true; this.setData({ list: this.data.list });
    try {
      if (action === 'assign') { await api.assignVisit(v.operId); wx.showToast({ title: '已分配给我' }); }
      else {
        const note = (this.data.notes[v.operId] != null ? this.data.notes[v.operId] : (v.visitNote || '')).trim();
        await api.recordVisit(v.operId, note, action === 'done' ? 'done' : 'pending');
        wx.showToast({ title: action === 'done' ? '访视已完成' : '已退回待访视' });
      }
    } catch (err) { wx.showToast({ title: err.message || '操作失败', icon: 'none' }); }
    this.load();
  },
  openPatient(e) {
    const operId = e.currentTarget.dataset.operId;
    if (operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(operId) });
  }
});
