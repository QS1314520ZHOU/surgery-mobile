const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', date: fmt.todayStr(), rooms: [], roomFilter: '全部', shownRooms: [], total: 0 },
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
      this.setData({ loading: false, rooms, total: data && data.total != null ? data.total : list.length });
      this.applyRoom();
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  applyRoom() {
    const f = this.data.roomFilter;
    this.setData({ shownRooms: f === '全部' ? this.data.rooms : this.data.rooms.filter(r => r.room === f) });
  },
  setRoom(e) { this.setData({ roomFilter: e.currentTarget.dataset.room }); this.applyRoom(); },
  openPatient(e) {
    const operId = e.currentTarget.dataset.operId;
    if (operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(operId) });
  }
});
