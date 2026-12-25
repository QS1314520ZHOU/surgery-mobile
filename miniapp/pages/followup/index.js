const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
Page({
  data: { loading: true, error: '', tasks: [], history: [], dueRule: '',
    formOperId: '', painScore: 2, nausea: '无', mobility: '可自主活动', sleep: '尚可',
    comment: '', submitting: false, errComment: false, staleText: '',
    nauseaOpts: ['无', '轻微', '明显'], mobilityOpts: ['可自主活动', '需搀扶', '卧床为主'],
    sleepOpts: ['好', '尚可', '差'] },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载，保留已填表单
    try {
      const [t, h] = await Promise.all([
        api.surveyTasks().catch(() => null), api.surveys().catch(() => null)]);
      if (seq !== this._seq) return;
      if (!t && !h) throw new Error('加载失败，请检查网络后重试');
      const tasks = t ? ((t.list) || []).map(x => Object.assign({}, x, {
        dueText: x.dueAt ? fmt.fmtList(x.dueAt, '') : '',
        statusLabel: x.status === 'submitted' ? '已提交' : '待填写' })) : this.data.tasks;
      const history = h ? ((h.list) || []).map(x => Object.assign({}, x, {
        timeText: fmt.fmtDetail(x.submittedAt || x.createdAt, ''),
        painText: fmt.fmtPain(x.painScore) })) : this.data.history;
      const pending = tasks.find(x => x.status === 'pending');
      // 当前表单任务已被提交（他端提交/刷新后状态变化）且非本人刚选的记录时，
      // 自动切到下一待填任务，避免对已提交任务重复填一份。
      let formOperId = this.data.formOperId;
      const cur = tasks.find(x => x.operId === formOperId);
      if (formOperId && this._chosenOperId !== formOperId && (!cur || cur.status === 'submitted'))
        formOperId = pending ? pending.operId : '';
      if (!formOperId && pending) formOperId = pending.operId;
      this._loaded = true;
      this.setData({ loading: false, error: '', tasks, history,
        staleText: (!t || !h) ? '部分数据刷新失败，以下含此前记录' : '',
        dueRule: fmt.fmtText(t && t.dueRule) || this.data.dueRule,
        formOperId });
    } catch (e) { if (seq !== this._seq) return;
      if (this._loaded) this.setData({ loading: false }); // 保留旧任务/记录
      else this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  chooseTask(e) { this._chosenOperId = e.currentTarget.dataset.operId;
    this.setData({ formOperId: e.currentTarget.dataset.operId }); },
  painChange(e) { this.setData({ painScore: e.detail.value }); },
  chip(e) { if (this.data.submitting) return;
    const d = {}; d[e.currentTarget.dataset.field] = e.currentTarget.dataset.value; this.setData(d); },
  input(e) { this.setData({ comment: e.detail.value, errComment: false }); },
  async submit() {
    if (this.data.submitting) return;
    if (!this.data.formOperId) { wx.showToast({ title: '暂无待填随访任务', icon: 'none', duration: 2500 }); return; }
    if ((this.data.comment || '').length > 500) { this.setData({ errComment: true });
      wx.showToast({ title: '补充说明不能超过 500 字（当前 ' + this.data.comment.length + ' 字）', icon: 'none', duration: 2500 }); return; }
    this.setData({ submitting: true });
    try {
      // 同一答卷重试复用幂等键（此前每次 Date.now() 新键，超时重试会重复落库）。
      const payload = { operId: this.data.formOperId, painScore: this.data.painScore,
        nausea: this.data.nausea, mobility: this.data.mobility, sleep: this.data.sleep,
        comment: this.data.comment };
      const sig = JSON.stringify(payload);
      if (sig !== this._idemSig) {
        this._idemSig = sig;
        this._idemKey = 'mp-survey-' + Date.now() + '-' + Math.random().toString(36).slice(2, 12);
      }
      await api.submitSurvey(Object.assign({}, payload, { idempotencyKey: this._idemKey }));
      this._idemKey = ''; this._idemSig = ''; this._chosenOperId = '';
      this.setData({ comment: '', formOperId: '' });
      wx.showToast({ title: '随访已提交' });
      await this.load();
    } catch (e) { wx.showToast({ title: e.message || '提交失败', icon: 'none', duration: 2500 }); }
    this.setData({ submitting: false });
  }
});
