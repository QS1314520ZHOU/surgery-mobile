const api = require('../../utils/api');
const fmt = require('../../utils/format');
const prefs = require('../../utils/prefs');
// max 与后端 QUESTIONNAIRE_FIELDS 一致（禁食/吸烟 200、补充说明 1000，其余 500）。
const FIELDS = [
  { key: 'allergy', label: '过敏史', required: true, max: 500, ph: '药物/食物过敏，没有请填“无”' },
  { key: 'medication', label: '长期用药', required: true, max: 500, ph: '正在服用的药物，没有请填“无”' },
  { key: 'fasting', label: '禁食情况', required: true, max: 200, ph: '最近一次进食/饮水时间' },
  { key: 'smoking', label: '吸烟饮酒', required: true, max: 200, ph: '是否吸烟饮酒及程度，没有请填“无”' },
  { key: 'chronic', label: '慢性病', required: true, max: 500, ph: '高血压/糖尿病等，没有请填“无”' },
  { key: 'note', label: '补充说明（选填）', required: false, max: 1000, ph: '其他想告诉医护的情况' }
];
const withLen = (answers, missing) => FIELDS.map(f => {
  const val = String((answers || {})[f.key] || '');
  return Object.assign({}, f, {
    len: val.length,
    answer: val,
    isMissing: !!(missing && missing[f.key])
  });
});
Page({
  data: { loading: true, error: '', surgeries: [], surgeryIndex: 0, surgeryLabel: '', operId: '',
    fields: withLen({}, {}), answers: {}, existing: null, reviewLabel: '', canEdit: true,
    submitting: false, formError: '', missing: {} },
  onShow() { this.setData({ fontClass: prefs.fontClass() }); this.load(); },
  onPullDownRefresh() { this.load().then(() => wx.stopPullDownRefresh()); },
  async load() {
    const seq = (this._seq = (this._seq || 0) + 1);
    if (!this._loaded) this.setData({ loading: true, error: '' }); // loading 仅首载
    try {
      const list = await api.surgeries();
      if (seq !== this._seq) return;
      const surgeries = (Array.isArray(list) ? list : (list && list.list) || [])
        .map(s => Object.assign({}, s, { label: (s.operName || s.name || '手术') + ' · ' + fmt.fmtList(s.planTime, '待定') }));
      // 返回页面保留已选手术，不重置选择
      let idx = surgeries.findIndex(s => s.operId === this.data.operId);
      if (idx < 0) idx = surgeries.findIndex(s => s.phase !== 'done' && s.phase !== 'cancelled');
      if (idx < 0) idx = 0;
      this._loaded = true;
      this.setData({ loading: false, error: '', surgeries, surgeryIndex: idx,
        surgeryLabel: (surgeries[idx] && surgeries[idx].label) || '',
        operId: surgeries[idx] ? surgeries[idx].operId : '' });
      // 有未提交修改时不拉旧问卷覆盖已填内容
      if (this.data.operId && !this._dirty) await this.loadExisting();
    } catch (e) { if (seq !== this._seq) return;
      if (this._loaded) this.setData({ loading: false }); // 保留旧表单
      else this.setData({ loading: false, error: e.message || '加载失败' }); }
  },
  async loadExisting() {
    // 切换手术请求序号：旧手术问卷不覆盖新选择
    const seq = (this._existSeq = (this._existSeq || 0) + 1);
    const operId = this.data.operId;
    try {
      const data = await api.preopQuestionnaire(operId);
      if (seq !== this._existSeq || operId !== this.data.operId) return;
      const list = data && Array.isArray(data.list) ? data.list : (data ? [data] : []);
      let existing = list.find(q => !q.operId || q.operId === operId) || list[0] || null;
      // 后端无问卷返回 {submitted:false,answers:null} 空视图，不能当已提交锁死表单。
      if (existing && (existing.submitted === false
        || (!existing.answers && !existing.submittedAt && !existing.reviewStatus))) existing = null;
      // 后端审核意见字段名为 comment，归一化为 reviewComment 供模板展示。
      if (existing) existing.reviewComment = fmt.fmtText(existing.reviewComment || existing.comment);
      const status = existing ? (existing.reviewStatus || '') : '';
      const answers = existing && existing.answers ? Object.assign({}, existing.answers) : {};
      this.setData({ existing, answers, fields: withLen(answers, {}),
        reviewLabel: { pending: '待医护审核', approved: '医护已审核', reviewed: '医护已审核',
          need_more: '需补充信息' }[status] || (existing ? '已提交' : ''),
        canEdit: !existing || status === 'need_more' });
    } catch (e) { if (seq !== this._existSeq) return;
      // 后端无问卷时返回空视图而非报错；此处失败是真失败，禁止按空白问卷提交覆盖
      this.setData({ canEdit: false,
        formError: '已填问卷加载失败，请下拉刷新重试后再填写' }); }
  },
  goPage(e) { wx.navigateTo({ url: e.currentTarget.dataset.url }); },
  pickSurgery(e) {
    const idx = Number(e.detail.value);
    this._dirty = false;
    this.setData({ surgeryIndex: idx,
      surgeryLabel: (this.data.surgeries[idx] && this.data.surgeries[idx].label) || '',
      operId: this.data.surgeries[idx].operId,
      existing: null, answers: {}, fields: withLen({}, {}), formError: '', missing: {} });
    this.loadExisting();
  },
  input(e) {
    const key = e.currentTarget.dataset.key;
    this._dirty = true;
    const answers = Object.assign({}, this.data.answers);
    answers[key] = e.detail.value;
    const missing = Object.assign({}, this.data.missing);
    const field = FIELDS.find(f => f.key === key);
    if (String(e.detail.value || '').trim() && String(e.detail.value).length <= (field ? field.max : 500)) delete missing[key];
    this.setData({ answers, fields: withLen(answers, missing), missing,
      formError: Object.keys(missing).length ? this.data.formError : '' });
  },
  async submit() {
    if (this.data.submitting || !this.data.operId || !this.data.canEdit) return;
    const overFields = FIELDS.filter(f => String(this.data.answers[f.key] || '').length > f.max);
    if (overFields.length) {
      const missing = {}; overFields.forEach(f => { missing[f.key] = true; });
      this.setData({ missing,
        formError: overFields.map(f => f.label + '不能超过 ' + f.max + ' 字（当前 '
          + String(this.data.answers[f.key]).length + ' 字）').join('；') });
      return;
    }
    const required = FIELDS.filter(f => f.required);
    const missingFields = required.filter(f => !String(this.data.answers[f.key] || '').trim());
    if (missingFields.length) {
      const missing = {}; missingFields.forEach(f => { missing[f.key] = true; });
      this.setData({ missing,
        formError: '请填写：' + missingFields.map(f => f.label).join('、') + '（没有请填“无”）' });
      return;
    }
    this.setData({ submitting: true, formError: '', missing: {} });
    try {
      // 同一答卷重试复用幂等键（超时重试不重复落库）；改了内容才换新键。
      const sig = this.data.operId + '|' + JSON.stringify(this.data.answers);
      if (sig !== this._idemSig) {
        this._idemSig = sig;
        this._idemKey = 'mp-pq-' + Date.now() + '-' + Math.random().toString(36).slice(2, 12);
      }
      await api.submitPreopQuestionnaire(this.data.operId, this.data.answers, this._idemKey);
      this._idemKey = ''; this._idemSig = '';
      this._dirty = false;
      wx.showToast({ title: '问卷已提交' });
      await this.loadExisting();
    } catch (e) { this.setData({ formError: e.message || '提交失败，请重试' }); }
    this.setData({ submitting: false });
  }
});
