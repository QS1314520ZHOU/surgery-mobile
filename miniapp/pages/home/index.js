const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');

Page({
  data: { loading: true, error: '', bound: false, surgery: null, surgeries: [], prep: null,
    pendingFollowup: 0, staleText: '', fontClass: '', acking: false, prepPublishedText: '',
    unread: 0, needAck: null, planTimeText: '', phaseStep: 0, cancelled: false, shortcuts: [
      { key: 'prep', icon: '✓', label: '术前准备', url: '/pages/prep/index' },
      { key: 'questionnaire', icon: '✎', label: '术前问卷', url: '/pages/questionnaire/index' },
      { key: 'education', icon: '☰', label: '健康宣教', url: '/pages/education/index' },
      { key: 'assistant', icon: '?', label: '智能问答', url: '/pages/assistant/index' },
      { key: 'followup', icon: '◷', label: '术后随访', url: '/pages/followup/index' },
      { key: 'diary', icon: '↗', label: '康复日记', url: '/pages/diary/index' },
      { key: 'consult', icon: '✉', label: '咨询留言', url: '/pages/consult/index' },
      { key: 'family', icon: '♡', label: '家属授权', url: '/pages/family-manage/index' }
    ] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1); // 请求序号：旧响应不覆盖新数据
    if (!api.getToken()) { this.setData({ loading: false, bound: false }); return; }
    // loading 仅首载；返回页面保留旧数据后台刷新，不整页闪 loading
    if (!this._loaded) this.setData({ loading: true, error: '', bound: true });
    else this.setData({ bound: true });
    try {
      const list = await api.surgeries();
      const surgeries = (Array.isArray(list) ? list : (list && list.list) || [])
        .map(s => Object.assign({}, s, { planText: fmt.fmtList(s.planTime, '待定'),
          roomText: fmt.fmtRoom(s.operRoom) }));
      let savedId = ''; try { savedId = wx.getStorageSync('home_oper_id') || ''; } catch (e) {}
      const surgery = surgeries.find(s => s.operId === savedId)
        || surgeries.find(s => s.phase !== 'done') || surgeries[0] || null;
      let prep = null;
      if (surgery) { try { prep = await api.prep(surgery.operId); } catch (e) {} }
      let unread = 0, needAck = null;
      try {
        const m = await api.messages();
        const msgs = (m && m.list) || [];
        unread = (m && m.unreadCount != null) ? m.unreadCount : msgs.filter(x => !x.read).length;
        needAck = msgs.find(x => x.needAck && !x.ackedAt) || null;
        if (unread > 0) wx.setTabBarBadge({ index: 2, text: fmt.fmtBadge(unread) });
        else wx.removeTabBarBadge({ index: 2 });
      } catch (e) {}
      let pendingFollowup = 0;
      try { const t = await api.surveyTasks();
        pendingFollowup = ((t && t.tasks) || []).filter(x => x.status !== 'submitted').length; } catch (e) {}
      const phase = surgery ? surgery.phase : '';
      const stepMap = { pending: 0, applied: 0, scheduled: 1, inRoom: 2, operStart: 2,
        operEnd: 3, anesEnd: 3, outRoom: 3, done: 3 };
      if (seq !== this._seq) return;
      this._loaded = true;
      this.setData({ loading: false, surgery, surgeries, prep, unread, needAck, pendingFollowup,
        cancelled: phase === 'cancelled',
        phaseStep: stepMap[phase] != null ? stepMap[phase] : 0,
        prepPublishedText: prep && prep.publishedAt ? fmt.fmtList(prep.publishedAt, '') : '',
        staleText: '', lastUpdated: fmt.fmtList(Date.now()),
        planTimeText: surgery ? fmt.fmtList(surgery.planTime, '待定') : '' });
    } catch (e) {
      if (seq !== this._seq) return;
      // 失败保留已有数据并标注更新时间
      if (this._loaded) this.setData({ loading: false,
        staleText: '刷新失败，以下为 ' + (this.data.lastUpdated || '此前') + ' 的数据' });
      else this.setData({ loading: false, error: e.message || '加载失败' });
    }
  },
  switchSurgery(e) {
    const id = e.currentTarget.dataset.id;
    try { wx.setStorageSync('home_oper_id', id); } catch (err) {}
    this.load();
  },
  goFollowup() { wx.navigateTo({ url: '/pages/followup/index' }); },
  goProgress() {
    const s = this.data.surgery;
    if (s) wx.navigateTo({ url: '/pages/progress/index?operId=' + encodeURIComponent(s.operId) });
  },
  goShortcut(e) {
    const item = this.data.shortcuts[e.currentTarget.dataset.index];
    if (item.tab) wx.switchTab({ url: item.url });
    else wx.navigateTo({ url: item.url });
  },
  goPage(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  goPrep() { wx.navigateTo({ url: '/pages/prep/index' }); },
  goBind() { wx.navigateTo({ url: '/pages/bind/index' }); },
  async ackNeed() {
    const m = this.data.needAck;
    if (!m || this.data.acking) return;
    // 待办类二次确认
    const ok = await new Promise(res => wx.showModal({ title: '确认收到',
      content: '确认已收到「' + (m.title || '该通知') + '」？', confirmText: '确认收到',
      confirmColor: '#1e6fd9', success: r => res(r.confirm) }));
    if (!ok) return;
    this.setData({ acking: true });
    try { await api.ackMessage(m.id); wx.showToast({ title: '已确认收到' }); await this.load(); }
    catch (e) { wx.showToast({ title: e.message || '确认失败', icon: 'none', duration: 2500 }); }
    this.setData({ acking: false });
  }
});
