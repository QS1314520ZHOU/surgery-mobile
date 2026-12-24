const api = require('../../utils/api');
const fmt = require('../../utils/format');
const FILTERS = [{ key: 'all', label: '全部' }, { key: 'pending', label: '待回复' }, { key: 'replied', label: '已回复' }];
Page({
  data: { loading: true, error: '', list: [], filters: FILTERS, filter: 'all',
    pendingCount: 0, disclaimer: '', replies: {} },
  onLoad(o) { if (o && o.filter) this.setData({ filter: o.filter }); },
  onShow() { if (api.ensureLogin()) this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  setFilter(e) { this.setData({ filter: e.currentTarget.dataset.key }); this.load(); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.consultMessages(this.data.filter);
      const list = ((data && data.list) || []).map(m => Object.assign({}, m, {
        timeText: fmt.fmtTime(m.createdAt), replied: m.status === 'replied' || !!m.reply,
        nameText: m.patientNameMasked || m.patientName || '患者',
        contentText: m.content || m.message || m.question || '',
        transferText: m.transferStatus || m.escalationStatus || (m.needHuman ? '已标记转人工处理' : '')
      }));
      this.setData({ loading: false, list,
        pendingCount: data && data.pendingCount != null ? data.pendingCount
          : list.filter(m => !m.replied).length,
        disclaimer: (data && data.disclaimer) || '' });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  onReply(e) {
    const replies = Object.assign({}, this.data.replies);
    replies[e.currentTarget.dataset.id] = e.detail.value;
    this.setData({ replies });
  },
  async reply(e) {
    const m = this.data.list[e.currentTarget.dataset.index];
    const text = ((this.data.replies[m.id]) || '').trim();
    if (!text) { wx.showToast({ title: '请填写回复内容', icon: 'none' }); return; }
    if (m.busy) return;
    m.busy = true; this.setData({ list: this.data.list });
    try { await api.replyConsult(m.id, text); wx.showToast({ title: '已回复' }); }
    catch (err) { wx.showToast({ title: err.message || '回复失败', icon: 'none' }); }
    this.load();
  },
  openPatient(e) {
    const operId = e.currentTarget.dataset.operId;
    if (operId) wx.navigateTo({ url: '/pages/patient-detail/index?operId=' + encodeURIComponent(operId) });
  }
});
