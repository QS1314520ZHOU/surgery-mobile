const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', invalid: '', view: null, token: '', fontClass: '' },
  onLoad(q) { this.setData({ token: (q && q.token) || '' }); },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    if (!this.data.token) { this.setData({ loading: false, invalid: '链接缺少授权信息' }); return; }
    this.setData({ loading: true, error: '', invalid: '' });
    try {
      const v = await api.familyView(this.data.token);
      v.planTimeText = fmt.fmtTime(v.planTime);
      v.estimatedText = v.estimatedEndTime ? fmt.fmtTime(v.estimatedEndTime) : '';
      v.updatedText = v.updatedAt ? fmt.fmtTime(v.updatedAt) : '';
      (v.nodes || []).forEach(n => { n.timeText = n.time ? fmt.fmtTime(n.time) : ''; });
      this.setData({ loading: false, view: v });
    } catch (e) {
      const msg = e.message || '';
      if (e.code === 410 || /过期|撤销|失效/.test(msg)) this.setData({ loading: false, invalid: '授权已过期或被撤销，请联系患者重新分享' });
      else if (e.code === 404) this.setData({ loading: false, invalid: '链接无效，请确认分享链接完整' });
      else this.setData({ loading: false, error: msg || '加载失败' });
    }
  },
  onShareAppMessage() {
    // 分享标题脱敏，不含姓名/诊断/手术名称
    return { title: '手术进度查看', path: '/pages/family/index?token=' + encodeURIComponent(this.data.token) };
  }
});
