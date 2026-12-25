const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { question: '', sending: false, fontClass: '', errQuestion: false, messages: [
    { role: 'assistant', text: '涉及诊断、用药和麻醉方案的问题，请直接咨询医护。' }] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); },
  input(e) { this.setData({ question: e.detail.value, errQuestion: false }); },
  async send() {
    const q = (this.data.question || '').trim();
    if (this.data.sending) return;
    if (!q) { this.setData({ errQuestion: true });
      wx.showToast({ title: '请输入您的问题', icon: 'none', duration: 2500 }); return; }
    if (q.length > 300) { this.setData({ errQuestion: true });
      wx.showToast({ title: '问题不能超过 300 字（当前 ' + q.length + ' 字）', icon: 'none', duration: 2500 }); return; }
    const messages = this.data.messages.concat([{ role: 'user', text: q }]);
    this.setData({ messages, question: '', sending: true });
    try {
      const r = await api.appHelp(q);
      const sources = ((r && r.sources) || []).filter(s => s && s.title).map(s => Object.assign({}, s, {
        title: fmt.fmtText(s.title),
        reviewLabel: s.reviewStatus === 'approved' ? '院内已审核'
          : (s.reviewed ? '已审核' : '待院方审核'),
        updatedText: s.updatedAt ? fmt.fmtDetail(s.updatedAt, '') : '' }));
      const mode = (r && r.mode) || '';
      messages.push({ role: 'assistant', text: fmt.fmtText(r && r.answer) || '暂未找到相关资料，请咨询医护。',
        mode,
        modeLabel: mode === 'llm' ? 'AI生成 · 基于院内已审核资料'
          : mode === 'retrieval' ? '资料检索'
          : mode === 'guide' ? '功能指南' : '', sources });
    } catch (e) {
      messages.push({ role: 'assistant', text: fmt.fmtText(e.message) || '服务暂不可用，请稍后重试或咨询医护。', mode: 'error' });
    }
    this.setData({ messages, sending: false });
    wx.pageScrollTo({ scrollTop: 100000, duration: 200 });
  }
});
