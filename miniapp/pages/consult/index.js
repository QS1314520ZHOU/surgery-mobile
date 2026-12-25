const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', list: [], content: '', sending: false, fontClass: '',
    surgeries: [], surgeryIndex: 0, surgeryLabel: '', operId: '', errContent: false, staleText: '',
    disclaimer: '这里不是急诊通道：如有紧急情况请立即联系病房医护或急诊，不要等待留言回复。' },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); this.startPoll(); },
  onHide() { this.stopPoll(); },
  onUnload() { this.stopPoll(); },
  startPoll() {
    this.stopPoll();
    this._timer = setInterval(async () => {
      if (this._polling) return; // 上一周期未返回不叠加请求
      this._polling = true;
      try {
        const first = !this._since;
        const r = await api.events(this._since);
        if (r && r.serverTime) this._since = r.serverTime;
        // 咨询页前台时 app 轮询让行，角标在此更新
        const n = r && r.unreadCount;
        if (n > 0) wx.setTabBarBadge({ index: 2, text: fmt.fmtBadge(n) });
        else if (n === 0) wx.removeTabBarBadge({ index: 2 });
        if (first) return; // 首次只建基线，避免把近24h旧回复误报为新回复
        const evts = (r && r.events) || [];
        if (evts.some(e => e.type === 'consult_reply' || e.type === 'consult' || e.type === 'consult_transfer')) {
          wx.showToast({ title: '医护有新回复', icon: 'none', duration: 2500 });
          this.load();
        }
      } catch (e) { /* 静默，下个周期重试 */ }
      this._polling = false;
    }, 30000);
  },
  stopPoll() { if (this._timer) { clearInterval(this._timer); this._timer = null; } },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载，保留旧留言与草稿
    try {
      const data = await api.consultMessages();
      try { const sl = await api.surgeries();
        const surgeries = (Array.isArray(sl) ? sl : (sl && sl.list) || [])
          .map(x => Object.assign({}, x, { label: (x.operName || x.name || '手术') + ' · ' + fmt.fmtList(x.planTime, '待定') }));
        if (surgeries.length) {
          let idx = surgeries.findIndex(x => x.operId === this.data.operId);
          if (idx < 0) idx = surgeries.findIndex(x => x.phase !== 'done' && x.phase !== 'cancelled');
          if (idx < 0) idx = 0;
          this.setData({ surgeries, staleText: '',
            surgeryIndex: idx,
            surgeryLabel: surgeries[idx].label || '',
            // operId 必须与所选标签一致：已选手术不在列表时回退到当前选项，
            // 不能标签显示 A 台、留言却关联已失效的旧 operId。
            operId: surgeries[idx].operId });
        } }
      catch (e) { this.setData({ staleText: '手术列表刷新失败，留言仍可提交' }); }
      if (!this.data.content) { try { const draft = wx.getStorageSync('consult_draft');
        if (draft) this.setData({ content: draft }); } catch (e) {} }
      if (seq !== this._seq) return;
      const list = ((data && data.list) || []).map(m => Object.assign({}, m, {
        reply: fmt.fmtText(m.reply),
        timeText: fmt.fmtList(m.createdAt || m.submittedAt, ''),
        repliedText: m.repliedAt ? fmt.fmtDetail(m.repliedAt, '') : '',
        statusLabel: m.reply ? '已回复' : '待回复'
      }));
      this._loaded = true;
      this.setData({ loading: false, error: '', list,
        disclaimer: fmt.fmtText(data && data.disclaimer) || this.data.disclaimer });
    } catch (e) { if (seq !== this._seq) return;
      if (this._loaded) this.setData({ loading: false }); // 保留旧列表
      else this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  input(e) { this.setData({ content: e.detail.value, errContent: false });
    try { wx.setStorageSync('consult_draft', e.detail.value); } catch (err) {} },
  pickSurgery(e) { const idx = Number(e.detail.value);
    this.setData({ surgeryIndex: idx,
      surgeryLabel: (this.data.surgeries[idx] && this.data.surgeries[idx].label) || '',
      operId: this.data.surgeries[idx].operId }); },
  async submit() {
    const content = (this.data.content || '').trim();
    if (!content) { this.setData({ errContent: true }); wx.showToast({ title: '请填写留言内容', icon: 'none', duration: 2500 }); return; }
    if (content.length > 500) { this.setData({ errContent: true });
      wx.showToast({ title: '留言内容不能超过 500 字（当前 ' + content.length + ' 字）', icon: 'none', duration: 2500 }); return; }
    if (this.data.sending) return;
    this.setData({ sending: true });
    try {
      const sig = (this.data.operId || '') + '|' + content;
      if (sig !== this._idemSig) {
        this._idemSig = sig;
        this._idemKey = 'mp-cm-' + Date.now() + '-' + Math.random().toString(36).slice(2, 12);
      }
      await api.submitConsultMessage(content, this.data.operId || undefined, this._idemKey);
      this._idemKey = ''; this._idemSig = '';
      this.setData({ content: '' }); try { wx.removeStorageSync('consult_draft'); } catch (e) {}
      wx.showToast({ title: '留言已提交' });
      await this.load();
    } catch (e) { wx.showToast({ title: e.message || '提交失败', icon: 'none', duration: 2500 }); }
    this.setData({ sending: false });
  }
});
