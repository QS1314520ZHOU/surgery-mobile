const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', date: fmt.todayStr(), rooms: [], roomFilter: '全部', shownRooms: [], total: 0, deptFilter: '全部科室', depts: ['全部科室'], statusFilter: '', keyword: '', missingRows: [] },
  onLoad(o) {
    const saved = wx.getStorageSync('schedule_filters') || {};
    this.setData({ roomFilter: saved.roomFilter || '全部', deptFilter: saved.deptFilter || '全部科室',
      statusFilter: (o && o.status) || saved.statusFilter || '', keyword: saved.keyword || '' });
  },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  onDateChange(e) { this.setData({ date: e.detail.value }); this.load(); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.schedule(this.data.date);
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
          const row = Object.assign({}, s, { clockText: fmt.fmtClock(s.planTime), conflict: '', overlap: false });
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
        return { room, rows };
      });
      const depts = ['全部科室'].concat(Array.from(new Set(list.map(x => x.srcDeptName).filter(Boolean))));
      this.setData({ loading: false, rooms, depts, total: data && data.total != null ? data.total : list.length });
      this.applyRoom();
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  applyRoom() {
    const { roomFilter, deptFilter, statusFilter, keyword } = this.data;
    wx.setStorageSync('schedule_filters', { roomFilter, deptFilter, statusFilter, keyword });
    const kw = keyword.trim();
    const match = r => (deptFilter === '全部科室' || r.srcDeptName === deptFilter)
      && (!statusFilter || (r.phaseLabel || r.scheduleFlag || '').includes(statusFilter)
        || (statusFilter === '急诊' && r.urgent) || (statusFilter === '待接' && !r.phaseLabel))
      && (!kw || [r.name, r.operName, r.srcDeptName, r.operRoom].join(' ').includes(kw));
    const shownRooms = this.data.rooms
      .filter(g => roomFilter === '全部' || g.room === roomFilter)
      .map(g => ({ room: g.room, rows: g.rows.filter(r => match(r) && fmt.parse(r.planTime)) }))
      .filter(g => g.rows.length);
    const missingRows = this.data.rooms.reduce((acc, g) =>
      acc.concat(g.rows.filter(r => match(r) && !fmt.parse(r.planTime))), []);
    this.setData({ shownRooms, missingRows });
  },
  setRoom(e) { this.setData({ roomFilter: e.currentTarget.dataset.room }); this.applyRoom(); },
  setDept(e) { this.setData({ deptFilter: e.currentTarget.dataset.dept }); this.applyRoom(); },
  setStatus(e) { this.setData({ statusFilter: e.currentTarget.dataset.status }); this.applyRoom(); },
  onKeyword(e) { this.setData({ keyword: e.detail.value }); this.applyRoom(); },
  openPatient(e) {
    const operId = e.currentTarget.dataset.operId;
    if (operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(operId) });
  }
});
