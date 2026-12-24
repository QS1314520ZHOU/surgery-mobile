const api = require('../../utils/api');
const fmt = require('../../utils/format');
Page({
  data: { loading: true, error: '', list: [], content: '', sending: false,
    disclaimer: '这里不是急诊通道：如有紧急情况请立即联系病房医护或急诊，不要等待留言回复。' },
  onShow() { this.load(); this.startPoll(); },
  onHide() { this.stopPoll(); },
  onUnload() { this.stopPoll(); },
  startPoll() {
    this.stopPoll();
    this._timer = setInterval(async () => {
      try {
        const first = !this._since;
        const r = await api.events(this._since);
        if (r && r.serverTime) this._since = r.serverTime;
        if (first) return; // 首次只建基线，避免把近24h旧回复误报为新回复
        const evts = (r && r.events) || [];
        if (evts.some(e => e.type === 'consult_reply' || e.type === 'consult')) {
          wx.showToast({ title: '医护有新回复', icon: 'none' });
          this.load();
        }
      } catch (e) { /* 静默，下个周期重试 */ }
    }, 30000);
  },
  stopPoll() { if (this._timer) { clearInterval(this._timer); this._timer = null; } },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const data = await api.consultMessages();
      const list = ((data && data.list) || []).map(m => Object.assign({}, m, {
        timeText: fmt.fmtTime(m.createdAt || m.submittedAt),
        repliedText: m.repliedAt ? fmt.fmtTime(m.repliedAt) : '',
        statusLabel: m.reply ? '已回复' : '待回复'
      }));
      this.setData({ loading: false, list,
        disclaimer: (data && data.disclaimer) || this.data.disclaimer });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  input(e) { this.setData({ content: e.detail.value }); },
  async submit() {
    const content = (this.data.content || '').trim();
    if (!content) { wx.showToast({ title: '请填写留言内容', icon: 'none' }); return; }
    if (this.data.sending) return;
    this.setData({ sending: true });
    try {
      await api.submitConsultMessage(content);
      this.setData({ content: '' });
      wx.showToast({ title: '留言已提交' });
      this.load();
    } catch (e) { wx.showToast({ title: e.message || '提交失败', icon: 'none' }); }
    this.setData({ sending: false });
  }
});
