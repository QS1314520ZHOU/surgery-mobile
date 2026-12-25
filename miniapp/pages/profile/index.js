const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
const config = require('../../utils/config');
Page({
  data: { loading: true, error: '', profile: null, initial: '患', shares: [], creating: false,
    surgeryCountText: '—', unreadCountText: '—',
    subscribeNote: '', sharePath: '', shareTarget: '', fontClass: '', revoking: '', subscribing: false, unbinding: false, staleText: '', fontScale: prefs.getFontScale(),
    fontOpts: [{ k: 'standard', label: '标准' }, { k: 'large', label: '大字' }, { k: 'xlarge', label: '特大字' }] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!api.getToken()) { this.setData({ loading: false, profile: null }); return; }
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载
    try {
      const profile = await api.profile();
      let shares = this.data.shares, sharesFail = false;
      try {
        const s = await api.familyShares();
        shares = ((s && s.list) || []).map(x => {
          const status = x.status === 'active' && x.expiresAt
            && new Date(x.expiresAt).getTime() <= Date.now() ? 'expired' : x.status;
          return Object.assign({}, x, {
          expiresText: x.expiresAt ? fmt.fmtList(x.expiresAt, '') : '',
          status,
          statusLabel: { active: '生效中', expired: '已过期', revoked: '已撤销' }[status] || status,
          scopeLabel: x.scope === 'progress' ? '仅进度' : '进度+等候提示'
        }); });
      } catch (e) { sharesFail = true; } // 保留旧授权记录，不误报「暂无授权」
      if (seq !== this._seq) return;
      this._loaded = true;
      this.setData({ loading: false, error: '', profile, shares,
        staleText: sharesFail ? '授权记录刷新失败，以下为此前记录' : '',
        // 头像姓名首字；缺失计数显示「—」（0 照常显示）
        initial: fmt.initial(profile && profile.name, '患'),
        surgeryCountText: fmt.fmtCount(profile && profile.surgeryCount),
        unreadCountText: fmt.fmtCount(profile && profile.unreadCount) });
    } catch (e) { if (seq !== this._seq) return;
      if (this._loaded) this.setData({ loading: false }); // 保留旧数据
      else this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  setFont(e) { const k = e.currentTarget.dataset.k;
    const saved = prefs.setFontScale(k);
    this.setData({ fontScale: k, fontClass: k === 'standard' ? '' : 'font-' + k });
    wx.showToast(saved ? { title: '字号已保存' }
      : { title: '字号保存失败', icon: 'none', duration: 2500 }); },
  goBind() { wx.navigateTo({ url: '/pages/bind/index' }); },
  // 使用说明真入口：文案全部取自现有页面说明，不新增承诺
  showHelp() {
    wx.showModal({ title: '使用说明', showCancel: false, confirmText: '知道了',
      confirmColor: config.colors.primary,
      content: '绑定住院信息后，可查看手术安排、进度与术前准备。\n'
        + '排班、进度与术后提醒会显示在消息中。\n'
        + '家属免登录看脱敏进度，到期失效，可随时撤销。\n'
        + '回答来自院内知识库并标注来源，仅供参考，不构成医疗建议；紧急情况请联系医护或急诊。\n'
        + '这里不是急诊通道：如有紧急情况请立即联系病房医护或急诊，不要等待留言回复。' });
  },
  goPage(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  async createShare() {
    if (this.data.creating) return;
    this.setData({ creating: true });
    try {
      const list = await api.surgeries();
      const surgeries = Array.isArray(list) ? list : (list && list.list) || [];
      if (!surgeries.length) { wx.showToast({ title: '暂无手术可授权', icon: 'none', duration: 2500 });
        this.setData({ creating: false }); return; }
      const primary = surgeries.find(x => x.phase !== 'done' && x.phase !== 'cancelled') || surgeries[0];
      const req = { operId: primary.operId, scope: 'progress_waiting', expiresInHours: 72 };
      const sig = JSON.stringify(req);
      if (sig !== this._idemSig) {
        this._idemSig = sig;
        this._idemKey = 'mp-fs-' + Date.now() + '-' + Math.random().toString(36).slice(2, 12);
      }
      const r = await api.createFamilyShare(Object.assign({}, req, { idempotencyKey: this._idemKey }));
      this._idemKey = ''; this._idemSig = '';
      this.setData({ sharePath: '/pages/family/index?token=' + encodeURIComponent(r.shareToken) });
      wx.showToast({ title: '授权已创建' });
      await this.load();
    } catch (e) { wx.showToast({ title: e.message || '创建失败', icon: 'none', duration: 2500 }); }
    this.setData({ creating: false });
  },
  async revoke(e) {
    if (this.data.revoking) return;
    const token = e.currentTarget.dataset.token;
    const ok = await new Promise(res => wx.showModal({ title: '撤销授权', confirmText: '撤销', confirmColor: config.colors.danger,
      content: '撤销后家属将无法再查看，确定吗？', success: r => res(r.confirm) }));
    if (!ok) return;
    this.setData({ revoking: token });
    try { await api.revokeFamilyShare(token); wx.showToast({ title: '已撤销' });
      if (this._shareTarget === token) { this._shareTarget = ''; this.setData({ shareTarget: '' }); }
      if (this.data.sharePath === '/pages/family/index?token=' + encodeURIComponent(token)) this.setData({ sharePath: '' });
      await this.load(); }
    catch (err) { wx.showToast({ title: err.message || '撤销失败', icon: 'none', duration: 2500 }); }
    this.setData({ revoking: '' });
  },
  // 列表每条记录的分享按钮：先记下所点记录，onShareAppMessage 再按它生成 path
  pickShare(e) {
    const token = (e.currentTarget.dataset && e.currentTarget.dataset.token) || '';
    this._shareTarget = token; // 同步存一份，不依赖 setData 时序
    this.setData({ shareTarget: token });
  },
  onShareAppMessage(res) {
    // open-type=share 时 res.target 即所点按钮，其 data-token 最可靠；bindtap 存的 shareTarget 兜底。
    // 右上角菜单分享（from=menu）不套用 shareTarget，避免误发此前点过的记录。
    const fromBtn = res && res.from === 'button';
    const token = fromBtn
      ? ((res.target && res.target.dataset && res.target.dataset.token) || this._shareTarget || this.data.shareTarget)
      : '';
    if (token) return { title: '手术进度查看', path: '/pages/family/index?token=' + encodeURIComponent(token) };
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
      const tmplIds = templates.slice(0, 3);
      wx.requestSubscribeMessage({ tmplIds,
        success: res => {
          // success 只表示调起完成，须看每个模板的 accept/reject 结果。
          const accepted = tmplIds.some(id => res && res[id] === 'accept');
          this.setData({ subscribing: false,
            subscribeNote: accepted ? '已开启订阅提醒，手术进度变化时将通过微信通知您'
              : '未开启订阅提醒，可稍后再试；站内消息仍可查看' });
        },
        fail: () => this.setData({ subscribing: false, subscribeNote: '未开启订阅，可稍后再试' }) });
    } catch (e) {
      this.setData({ subscribing: false,
        subscribeNote: '小程序订阅消息待开通，当前请在站内消息查看提醒。' });
    }
  },
  async unbind() {
    if (this.data.unbinding) return;
    const ok = await new Promise(res => wx.showModal({ title: '解除绑定', confirmText: '解除绑定', confirmColor: config.colors.danger,
      content: '解绑后需重新绑定才能查看，确定吗？', success: r => res(r.confirm) }));
    if (!ok) return;
    this.setData({ unbinding: true });
    try { await api.unbind(); }
    catch (e) {
      // 401 已由 api 层清 token 跳绑定；其余失败不假装解绑成功
      if (e.code !== 401) { this.setData({ unbinding: false });
        wx.showToast({ title: e.message || '解除绑定失败，请重试', icon: 'none', duration: 2500 }); return; }
    }
    api.clearToken();
    prefs.clearPatientLocal();
    wx.reLaunch({ url: '/pages/bind/index',
      fail: () => this.setData({ unbinding: false }) });
  }
});
