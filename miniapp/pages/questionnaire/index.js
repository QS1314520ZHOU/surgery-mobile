
const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
const FIELDS = [
  { key: 'allergy', label: '过敏史', ph: '药物/食物过敏，没有请填“无”' },
  { key: 'medication', label: '长期用药', ph: '正在服用的药物，没有请填“无”' },
  { key: 'fasting', label: '禁食情况', ph: '最近一次进食/饮水时间' },
  { key: 'smoking', label: '吸烟饮酒', ph: '是否吸烟饮酒及程度，没有请填“无”' },
  { key: 'chronic', label: '慢性病', ph: '高血压/糖尿病等，没有请填“无”' },
  { key: 'note', label: '补充说明（选填）', ph: '其他想告诉医护的情况' }
];
Page({
  data: { loading: true, error: '', surgeries: [], surgeryIndex: 0, operId: '',
    fields: FIELDS, answers: {}, existing: null, reviewLabel: '', canEdit: true,
    submitting: false, formError: '', missing: {} },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    this.setData({ loading: true, error: '' });
    try {
      const list = await api.surgeries();
      const surgeries = (Array.isArray(list) ? list : (list && list.list) || [])
        .map(s => Object.assign({}, s, { label: (s.operName || s.name || '手术') + ' · ' + fmt.fmtTime(s.planTime) }));
      let idx = surgeries.findIndex(s => s.phase !== 'done');
      if (idx < 0) idx = 0;
      this.setData({ loading: false, surgeries, surgeryIndex: idx,
        operId: surgeries[idx] ? surgeries[idx].operId : '' });
      if (this.data.operId) await this.loadExisting();
    } catch (e) { this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  async loadExisting() {
    try {
      const data = await api.preopQuestionnaire(this.data.operId);
      const list = data && Array.isArray(data.list) ? data.list : (data ? [data] : []);
      const existing = list.find(q => !q.operId || q.operId === this.data.operId) || list[0] || null;
      const status = existing ? (existing.reviewStatus || '') : '';
      this.setData({ existing,
        answers: existing && existing.answers ? Object.assign({}, existing.answers) : {},
        reviewLabel: { pending: '待医护审核', approved: '医护已审核', reviewed: '医护已审核',
          need_more: '需补充信息' }[status] || (existing ? '已提交' : ''),
        canEdit: !existing || status === 'need_more' });
    } catch (e) { /* 尚无问卷：保留空白表单 */ this.setData({ existing: null, canEdit: true }); }
  },
  goPage(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  pickSurgery(e) {
    const idx = Number(e.detail.value);
    this.setData({ surgeryIndex: idx, operId: this.data.surgeries[idx].operId,
      existing: null, answers: {}, formError: '', missing: {} });
    this.loadExisting();
  },
  input(e) {
    const key = e.currentTarget.dataset.key;
    const answers = Object.assign({}, this.data.answers);
    answers[key] = e.detail.value;
    const missing = Object.assign({}, this.data.missing);
    if (String(e.detail.value || '').trim()) delete missing[key];
    this.setData({ answers, missing,
      formError: Object.keys(missing).length ? this.data.formError : '' });
  },
  async submit() {
    if (this.data.submitting || !this.data.operId || !this.data.canEdit) return;
    const required = FIELDS.slice(0, 5);
    const missingFields = required.filter(f => !String(this.data.answers[f.key] || '').trim());
    if (missingFields.length) {
      const missing = {}; missingFields.forEach(f => { missing[f.key] = true; });
      this.setData({ missing,
        formError: '请填写：' + missingFields.map(f => f.label).join('、') + '（没有请填“无”）' });
      return;
    }
    this.setData({ submitting: true, formError: '', missing: {} });
    try {
      await api.submitPreopQuestionnaire(this.data.operId, this.data.answers);
      wx.showToast({ title: '问卷已提交' });
      await this.loadExisting();
    } catch (e) { this.setData({ formError: e.message || '提交失败，请重试' }); }
    this.setData({ submitting: false });
  }
});
