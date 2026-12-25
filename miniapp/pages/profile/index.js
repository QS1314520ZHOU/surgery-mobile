const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', profile: null, initial: '患', shares: [], creating: false,
    subscribeNote: '', sharePath: '', fontClass: '', revoking: '', subscribing: false, unbinding: false, fontScale: prefs.getFontScale(),
    fontOpts: [{ k: 'standard', label: '标准' }, { k: 'large', label: '大字' }, { k: 'xlarge', label: '特大字' }] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    if (!api.getToken()) { this.setData({ loading: false, profile: null }); return; }
    this.setData({ loading: true, error: '' });
    try {
      const profile = await api.profile();
      let shares = [];
      try {
        const s = await api.familyShares();
        shares = ((s && s.list) || []).map(x => Object.assign({}, x, {
          expiresText: x.expiresAt ? fmt.fmtTime(x.expiresAt) : '',
          statusLabel: { active: '生效中', expired: '已过期', revoked: '已撤销' }[x.status] || x.status,
          scopeLabel: x.scope === 'progress' ? '仅进度' : '进度+等候提示'
        }));
      } catch (e) {}
      this.setData({ loading: false, profile, shares,
        initial: (Array.from(String((profile && profile.name) || '').trim())[0] || '患') });
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  setFont(e) { const k = e.currentTarget.dataset.k; prefs.setFontScale(k);
    this.setData({ fontScale: k, fontClass: prefs.fontClass() });
    wx.showToast({ title: '字号已保存' }); },
  goBind() { wx.navigateTo({ url: '/pages/bind/index' }); },
  goPage(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  async createShare() {
    if (this.data.creating) return;
    this.setData({ creating: true });
    try {
      const list = await api.surgeries();
      const surgeries = Array.isArray(list) ? list : (list && list.list) || [];
      if (!surgeries.length) { wx.showToast({ title: '暂无手术可授权', icon: 'none', duration: 2500 });
        this.setData({ creating: false }); return; }
      const r = await api.createFamilyShare({ operId: surgeries[0].operId, scope: 'progress_waiting', expiresInHours: 72 });
      this.setData({ sharePath: '/pages/family/index?token=' + encodeURIComponent(r.shareToken) });
      wx.showToast({ title: '授权已创建' });
      await this.load();
    } catch (e) { wx.showToast({ title: e.message || '创建失败', icon: 'none', duration: 2500 }); }
    this.setData({ creating: false });
  },
  async revoke(e) {
    if (this.data.revoking) return;
    const token = e.currentTarget.dataset.token;
    const ok = await new Promise(res => wx.showModal({ title: '撤销授权', confirmText: '撤销', confirmColor: '#d93025',
      content: '撤销后家属将无法再查看，确定吗？', success: r => res(r.confirm) }));
    if (!ok) return;
    this.setData({ revoking: token });
    try { await api.revokeFamilyShare(token); wx.showToast({ title: '已撤销' }); await this.load(); }
    catch (err) { wx.showToast({ title: err.message || '撤销失败', icon: 'none', duration: 2500 }); }
    this.setData({ revoking: '' });
  },
  onShareAppMessage() {
    if (this.data.sharePath) return { title: '手术进度查看', path: this.data.sharePath };
    return { title: '手术服务', path: '/pages/home/index' };
  },
  async subscribe() {
    if (this.data.subscribing) return;
    this.setData({ subscribing: true });
    try {
      const cfg = await api.platformConfig();
      let templates = (cfg && (cfg.subscribeTemplates || cfg.subscribeTemplateIds || cfg.templates)) || [];
      if (templates && !Array.isArray(templates)) templates = Object.values(templates);
      templates = templates.filter(Boolean);
      const enabled = cfg && (cfg.wechatMiniEnabled || cfg.subscribeMessageEnabled);
      if (!enabled) {
        this.setData({ subscribing: false,
          subscribeNote: '小程序订阅消息待开通，当前请在站内消息查看提醒。' });
        return;
      }
      if (!templates.length) {
        this.setData({ subscribing: false,
          subscribeNote: '订阅消息已开通但模板待配置，请联系医院管理员。' });
        return;
      }
      wx.requestSubscribeMessage({ tmplIds: templates.slice(0, 3),
        success: () => this.setData({ subscribing: false, subscribeNote: '订阅授权已提交' }),
        fail: () => this.setData({ subscribing: false, subscribeNote: '未开启订阅，可稍后再试' }) });
    } catch (e) {
      this.setData({ subscribing: false,
        subscribeNote: '小程序订阅消息待开通，当前请在站内消息查看提醒。' });
    }
  },
  async unbind() {
    if (this.data.unbinding) return;
    const ok = await new Promise(res => wx.showModal({ title: '解除绑定', confirmText: '解除绑定', confirmColor: '#d93025',
      content: '解绑后需重新绑定才能查看，确定吗？', success: r => res(r.confirm) }));
    if (!ok) return;
    this.setData({ unbinding: true });
    try { await api.unbind(); } catch (e) {}
    api.clearToken();
    wx.reLaunch({ url: '/pages/bind/index',
      fail: () => this.setData({ unbinding: false }) });
  }
});
