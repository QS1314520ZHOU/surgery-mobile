const api = require('../../utils/api');
const fmt = require('../../utils/format');
const config = require('../../utils/config');
const ai = require('../../utils/ai');
const FILTERS = [{ key: 'all', label: '全部' }, { key: 'pending', label: '待访视' }, { key: 'done', label: '已完成' }];
Page({
  data: { loading: true, error: '', list: [], filters: FILTERS, filter: 'all',
    pendingCount: null, surveyPendingCount: null, notes: {}, selected: {}, selectedCount: 0, batchBusy: false, assigneeFilter: '全部负责人', assignees: ['全部负责人'], shownList: [] },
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
      const data = await api.visits(filter);
      if (seq !== this._seq) return; // 后发先至不覆盖
      const list = ((data && data.list) || []).map(v => Object.assign({}, v, {
        timeText: fmt.fmtTime(v.planTime),
        roomText: fmt.roomLabel(v.roomName),
        avatarText: fmt.firstChar(v.patientName),
        sex: fmt.sexLabel(v.sex),
        done: v.visitStatus === 'done',
        surveyText: v.survey ? ['疼痛 ' + fmt.fmtPain(v.survey.pain), '恶心 ' + fmt.orDash(v.survey.nausea),
          '活动 ' + fmt.orDash(v.survey.activity), '睡眠 ' + fmt.orDash(v.survey.sleep)].join(' · ') : ''
      }));
      const assignees = ['全部负责人', '未分配'].concat(Array.from(new Set(list.map(v => v.assignee).filter(Boolean))));
      // 患者详情「访视记录整理」填入：仅填表单待人工确认，不自动保存；消费后即清
      const pending = ai.peekPendingVisitDraft();
      let filled = false;
      let filledOperId = '';
      if (pending && list.some(v => v.operId === pending.operId)) {
        const text = ai.takePendingVisitDraft(pending.operId);
        const notes = Object.assign({}, this.data.notes);
        const cur = (notes[pending.operId] || '').trim();
        // 已手写内容不覆盖：整理结果追加其后
        notes[pending.operId] = !cur || cur === text || cur.includes(text) ? (cur || text) : cur + '\n' + text;
        // 填入患者可能被责任人筛选挡住，重置筛选确保可见
        this.setData({ notes, assigneeFilter: '全部负责人' });
        filled = true; filledOperId = pending.operId;
      } else if (pending && !this._pendingWarned) {
        // 患者不在当前访视列表：明说并保留暂存（10 分钟过期），可切换筛选后填入
        this._pendingWarned = true;
        wx.showToast({ title: '未在当前访视列表找到该患者，整理结果暂保留，可切换筛选查看',
          icon: 'none', duration: 3000 });
      }
      list.forEach(v => {
        const val = this.data.notes[v.operId] != null ? this.data.notes[v.operId] : (v.visitNote || '');
        v.noteValue = val; v.noteLen = val.length;
      });
      this._loadedFilter = filter;
      if (filled) wx.showToast({ title: '整理结果已填入访视记录，未保存', icon: 'none', duration: 2500 });
      this.setData({ loading: false, list, assignees,
        pendingCount: data && data.pendingCount != null ? data.pendingCount : null,
        surveyPendingCount: data && data.surveyPendingCount != null ? data.surveyPendingCount : null });
      this.applyAssignee();
      if (filled) {
        // 定位到已填入的患者卡片，免在长列表里找
        const idx = this.data.shownList.findIndex(v => v.operId === filledOperId);
        if (idx >= 0 && wx.pageScrollTo) {
          const scroll = () => wx.pageScrollTo({ selector: '#visit-card-' + idx, duration: 300 });
          if (wx.nextTick) wx.nextTick(scroll); else setTimeout(scroll, 50);
        }
      }
    } catch (e) {
      if (seq !== this._seq) return;
      if (hasOld) { this.setData({ loading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ loading: false, error: e.message || '加载失败' });
    }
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
    const operId = e.currentTarget.dataset.operId;
    const val = e.detail.value || '';
    const notes = Object.assign({}, this.data.notes);
    notes[operId] = val;
    const patchLen = arr => arr.map(v =>
      v.operId === operId ? Object.assign({}, v, { noteLen: val.length, noteValue: val }) : v);
    this.setData({
      notes,
      list: patchLen(this.data.list),
      shownList: patchLen(this.data.shownList)
    });
  },
  async act(e) {
    const { index, action } = e.currentTarget.dataset;
    const v = this.data.list.find(x => x.operId === e.currentTarget.dataset.operId) || this.data.list[index];
    if (!v || v.busy) return;
    // 访视退回二次确认
    if (action === 'pending') {
      const ok = await new Promise(r => wx.showModal({
        title: '退回待访视', content: '确认将该访视退回待访视状态？',
        confirmText: '确认退回', confirmColor: config.dangerColor, cancelText: '取消',
        success: res => r(!!res.confirm), fail: () => r(false)
      }));
      if (!ok) return;
    }
    const noteLenErr = action !== 'assign'
      ? fmt.lenError((this.data.notes[v.operId] != null ? this.data.notes[v.operId] : (v.visitNote || '')).trim(), 1000, '访视记录') : '';
    if (noteLenErr) { wx.showToast({ title: noteLenErr, icon: 'none', duration: 2500 }); return; }
    v.busy = true; this.setData({ list: this.data.list, shownList: this.data.shownList });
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
    const on = !!selected[id];
    const patchSel = arr => arr.map(v =>
      v.operId === id ? Object.assign({}, v, { selected: on }) : v);
    this.setData({
      selected, selectedCount: Object.keys(selected).length,
      list: patchSel(this.data.list),
      shownList: patchSel(this.data.shownList)
    });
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
