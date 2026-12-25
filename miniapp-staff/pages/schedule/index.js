const api = require('../../utils/api');
const fmt = require('../../utils/format');
const ai = require('../../utils/ai');
Page({
  data: { loading: true, error: '', date: fmt.todayStr(), dateText: fmt.fmtDate(fmt.todayStr()), rooms: [], roomFilter: '全部', shownRooms: [], total: 0, totalText: '—', deptFilter: '全部科室', depts: ['全部科室'], statusFilter: '', keyword: '', missingRows: [], aiExplain: null, aiBusy: false, aiError: '' },
  onLoad(o) {
    let saved = {};
    try { saved = wx.getStorageSync('schedule_filters') || {}; } catch (e) { saved = {}; }
    // 关键词不持久化（可能含患者姓名）；旧缓存中的 keyword 直接丢弃
    this.setData({ roomFilter: saved.roomFilter || '全部', deptFilter: saved.deptFilter || '全部科室',
      statusFilter: (o && o.status) || saved.statusFilter || '' });
  },
  onShow() {
    if (!api.ensureLogin()) return;
    this.consumePendingFilter();
    this.load();
  },
  // 工作台统计卡经 globalData 传入的一次性筛选意图（tabBar 页不能 navigateTo 带参，onLoad 的
  // o.status 仅作兼容保留）；消费后清除，之后手动切 tab 保留用户自己在排班页设的筛选
  consumePendingFilter() {
    const app = getApp();
    const pending = app && app.globalData ? app.globalData.schedulePendingFilter : null;
    if (!pending) return;
    app.globalData.schedulePendingFilter = null;
    const patch = { statusFilter: pending.status || '' };
    if (pending.date && pending.date !== this.data.date) {
      patch.date = pending.date;
      patch.dateText = fmt.fmtDate(pending.date);
    }
    this.setData(patch);
    this.persistFilters();
    if (this.data.rooms.length) this.applyRoom(); // 先按已有数据即时筛选，load() 返回后再刷新
  },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  onDateChange(e) { this.setData({ date: e.detail.value, dateText: fmt.fmtDate(e.detail.value) }); this.load(); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    const date = this.data.date;
    // 同日期返回时保留旧数据后台刷新；切换日期则整页加载，避免旧日期排班误读
    const hasOld = this.data.rooms.length > 0 && this._loadedDate === date;
    this.setData({ loading: !hasOld, error: '' });
    try {
      const data = await api.schedule(date);
      if (seq !== this._seq) return; // 后发先至不覆盖
      const list = ((data && data.list) || []).slice().sort((a, b) =>
        String(a.operRoom || '').localeCompare(String(b.operRoom || '')) ||
        (fmt.parse(a.planTime) || 0) - (fmt.parse(b.planTime) || 0));
      // 按手术间分组；同间与上一台未完成手术计划间隔 <30 分钟提示，重叠标红（计划推算，需人工核对）
      const byRoom = {};
      list.forEach(s => {
        const room = s.operRoom || '手术间待定';
        (byRoom[room] = byRoom[room] || []).push(s);
      });
      const rooms = Object.keys(byRoom).sort().map(room => {
        let last = null;
        const rows = byRoom[room].map(s => {
          const row = Object.assign({}, s, { clockText: fmt.fmtClock(s.planTime), roomText: fmt.roomLabel(s.operRoom), conflict: '', overlap: false });
          const t = fmt.parse(s.planTime);
          if (last && t) {
            const gap = Math.round((t - last) / 60000);
            if (gap < 0) { row.conflict = '与上一台计划时间重叠约 ' + (-gap) + ' 分钟'; row.overlap = true; }
            else if (gap === 0) { row.conflict = '与上一台计划时刻相同（重叠）'; row.overlap = true; }
            else if (gap < 30) row.conflict = '与上一台计划间隔约 ' + gap + ' 分钟';
          }
          const done = /完成|结束|术后|取消/.test(s.phaseLabel || s.scheduleFlag || '');
          if (t && !done) last = t;
          return row;
        });
        return { room, roomText: fmt.roomLabel(room), rows };
      });
      const depts = ['全部科室'].concat(Array.from(new Set(list.map(x => x.srcDeptName).filter(Boolean))));
      this._loadedDate = date;
      this.setData({ loading: false, rooms, depts,
        total: data && data.total != null ? data.total : list.length,
        totalText: fmt.fmtCount(data && data.total != null ? data.total : list.length) });
      this.applyRoom();
    } catch (e) {
      if (seq !== this._seq) return;
      if (hasOld) { this.setData({ loading: false });
        wx.showToast({ title: '刷新失败，显示上次数据', icon: 'none', duration: 2500 }); }
      else this.setData({ loading: false, error: e.message || '加载失败' });
    }
  },
  persistFilters() {
    const { roomFilter, deptFilter, statusFilter } = this.data;
    try { wx.setStorageSync('schedule_filters', { roomFilter, deptFilter, statusFilter }); } catch (e) {}
  },
  applyRoom() {
    const { roomFilter, deptFilter, statusFilter, keyword } = this.data;
    const kw = keyword.trim();
    const match = r => (deptFilter === '全部科室' || r.srcDeptName === deptFilter)
      && (!statusFilter || (r.phaseLabel || r.scheduleFlag || '').includes(statusFilter)
        || (statusFilter === '急诊' && r.urgent) || (statusFilter === '待接' && !r.phaseLabel))
      && (!kw || [r.name, r.operName, r.srcDeptName, r.operRoom, r.roomText].join(' ').includes(kw));
    const shownRooms = this.data.rooms
      .filter(g => roomFilter === '全部' || g.room === roomFilter)
      .map(g => ({ room: g.room, roomText: g.roomText, rows: g.rows.filter(r => match(r) && fmt.parse(r.planTime)) }))
      .filter(g => g.rows.length);
    const missingRows = this.data.rooms.reduce((acc, g) =>
      acc.concat(g.rows.filter(r => match(r) && !fmt.parse(r.planTime))), []);
    this.setData({ shownRooms, missingRows });
  },
  setRoom(e) { this.setData({ roomFilter: e.currentTarget.dataset.room }); this.persistFilters(); this.applyRoom(); },
  setDept(e) { this.setData({ deptFilter: e.currentTarget.dataset.dept }); this.persistFilters(); this.applyRoom(); },
  setStatus(e) { this.setData({ statusFilter: e.currentTarget.dataset.status }); this.persistFilters(); this.applyRoom(); },
  onKeyword(e) { this.setData({ keyword: e.detail.value }); this.applyRoom(); },
  // ---- AI 排班冲突解释：issues 列表 + 草稿，仅提示人工核对 ----
  async genAiExplain() {
    if (this.data.aiBusy) return;
    const date = this.data.date;
    this.setData({ aiBusy: true, aiError: '' });
    try {
      const r = (await api.aiScheduleExplain(date)) || {};
      const issues = (Array.isArray(r.issues) ? r.issues : []).map(it => ({
        type: ai.issueTypeLabel(it && it.type),
        roomText: fmt.roomLabel(it && it.roomName, '手术间未记录'),
        detail: fmt.fmtEmbeddedTime((it && it.detail) || '') }));
      const draft = (r.draftText || '').trim() ||
        issues.map(it => it.roomText + ' · ' + it.type + (it.detail ? '：' + it.detail : '')).join('\n');
      this.setData({ aiExplain: { modeLabel: ai.modeLabel(r.mode), modeClass: ai.modeTagClass(r.mode),
        model: r.mode === 'llm' ? (r.model || '') : '',
        note: fmt.fmtEmbeddedTime(r.note || ''), dateText: fmt.fmtDate(r.date || date), issues, draft } });
      wx.showToast({ title: issues.length || draft ? '排班解释已生成' : '未生成排班解释', icon: 'none', duration: 2000 });
    } catch (e) {
      this.setData({ aiError: e.message || '生成失败，请重试' });
    }
    this.setData({ aiBusy: false });
  },
  onAiExplainDraft(e) { this.setData({ 'aiExplain.draft': e.detail.value }); },
  copyAiExplain() { ai.copyText(this.data.aiExplain && this.data.aiExplain.draft, '排班解释已复制'); },
  openPatient(e) {
    const operId = e.currentTarget.dataset.operId;
    if (operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(operId) });
  }
});
