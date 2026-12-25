const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
const config = require('../../utils/config');
Page({
  data: { loading: true, error: '', surgeries: [], surgeryIndex: 0, surgeryLabel: '', shares: [],
    scope: 'progress_waiting', hours: 72, creating: false, sharePath: '', shareTarget: '', fontClass: '', revoking: '', staleText: '',
    scopeOpts: [{ v: 'progress_waiting', label: '进度+等候提示' }, { v: 'progress', label: '仅进度' }],
    hourOpts: [{ v: 24, label: '24小时' }, { v: 72, label: '72小时' }, { v: 168, label: '7天' }] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载
    try {
      const [s, sh] = await Promise.all([api.surgeries(), api.familyShares().catch(() => null)]);
      const surgeries = (Array.isArray(s) ? s : (s && s.list) || [])
        .map(x => Object.assign({}, x, { label: (x.operName || x.name || '手术') + ' · ' + fmt.fmtList(x.planTime, '待定') }));
      const shares = sh ? ((sh.list) || []).map(x => {
        // 缓存旧列表时按到期时间复核状态，不把已过期显示为生效中。
        const status = x.status === 'active' && x.expiresAt
          && new Date(x.expiresAt).getTime() <= Date.now() ? 'expired' : x.status;
        return Object.assign({}, x, {
        expiresText: x.expiresAt ? fmt.fmtList(x.expiresAt, '') : '',
        createdText: x.createdAt ? fmt.fmtList(x.createdAt, '') : '',
        status,
        statusLabel: { active: '生效中', expired: '已过期', revoked: '已撤销' }[status] || status,
        scopeLabel: x.scope === 'progress' ? '仅进度' : '进度+等候提示' }); }) : this.data.shares;
      if (seq !== this._seq) return;
      this._loaded = true;
      // 按 operId 保留已选手术（列表顺序变化时不静默换台）；首次默认非取消/非完成。
      let sIdx = surgeries.findIndex(x => x.operId === this._operId);
      if (sIdx < 0) sIdx = surgeries.findIndex(x => x.phase !== 'done' && x.phase !== 'cancelled');
      if (sIdx < 0) sIdx = 0;
      this._operId = surgeries[sIdx] ? surgeries[sIdx].operId : '';
      this.setData({ loading: false, error: '', surgeries, shares,
        staleText: sh ? '' : '授权记录刷新失败，以下为此前记录',
        surgeryIndex: sIdx,
        surgeryLabel: (surgeries[sIdx] && surgeries[sIdx].label) || '' });
    } catch (e) { if (seq !== this._seq) return;
      if (this._loaded) this.setData({ loading: false }); // 保留旧记录
      else this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  pickSurgery(e) { const idx = Number(e.detail.value);
    this._operId = this.data.surgeries[idx] ? this.data.surgeries[idx].operId : '';
    this.setData({ surgeryIndex: idx,
      surgeryLabel: (this.data.surgeries[idx] && this.data.surgeries[idx].label) || '' }); },
  chip(e) { if (this.data.creating) return;
    const d = {}; d[e.currentTarget.dataset.field] = e.currentTarget.dataset.value; this.setData(d); },
  async create() {
    if (this.data.creating) return;
    const surgery = this.data.surgeries[this.data.surgeryIndex];
    if (!surgery) { wx.showToast({ title: '暂无手术可授权', icon: 'none', duration: 2500 }); return; }
    this.setData({ creating: true });
    try {
      const req = { operId: surgery.operId,
        scope: this.data.scope, expiresInHours: Number(this.data.hours) };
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
  }
});
