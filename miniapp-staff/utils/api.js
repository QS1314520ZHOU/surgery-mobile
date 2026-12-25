// 请求封装：token 存储、X-Token 头、业务码处理、401 跳登录页
const config = require('./config');
const TOKEN_KEY = 'staff_token';
const USER_KEY = 'staff_user';

function baseUrl() {
  // 本地覆盖仅允许 HTTPS 或本机回环 HTTP，避免 token 被发往任意明文地址；去尾斜杠防双斜杠
  try {
    const override = String(wx.getStorageSync('api_base_url') || '').trim().replace(/\/+$/, '');
    if (/^https:\/\/[^\s/]+/.test(override) ||
        /^http:\/\/(127\.0\.0\.1|localhost)(:\d+)?$/.test(override)) return override;
  } catch (e) { /* 存储不可用时用默认地址 */ }
  const configured = String(config.baseUrl || '').trim().replace(/\/+$/, '');
  // 未配置或仍是占位域名时返回空，request 如实报错，不向占位地址发请求
  if (!configured || /example\.com/i.test(configured)) return '';
  return configured;
}
function getToken() { try { return wx.getStorageSync(TOKEN_KEY) || ''; } catch (e) { return ''; } }
function setToken(t) { try { wx.setStorageSync(TOKEN_KEY, t || ''); return true; } catch (e) { return false; } }
function getUser() { try { return wx.getStorageSync(USER_KEY) || null; } catch (e) { return null; } }
function setUser(u) { try { wx.setStorageSync(USER_KEY, u || ''); return true; } catch (e) { return false; } }
function clearSession() {
  // 一并清排班筛选缓存（旧版本曾持久化搜索关键词，可能含患者姓名）
  try { wx.removeStorageSync(TOKEN_KEY); wx.removeStorageSync(USER_KEY);
    wx.removeStorageSync('schedule_filters'); } catch (e) {}
}

let redirecting = false;
function goLogin() {
  if (redirecting) return;
  redirecting = true;
  clearSession();
  wx.reLaunch({ url: '/pages/login/index', complete: () => { redirecting = false; } });
}
// tab 页 onShow 调用：未登录跳登录页，返回是否已登录
function ensureLogin() {
  if (getToken()) return true;
  goLogin();
  return false;
}

/**
 * @param {string} method GET/POST
 * @param {string} path 以 /api 开头
 * @param {object} [data]
 * @param {object} [opts] {auth=true, silent401=false}
 * @returns {Promise<any>} 后端 ApiResponse.data
 */

// 创建类请求幂等键：前端生成 UUID，后端按 idempotencyKey 去重防重复落库
function uuid() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = Math.random() * 16 | 0;
    return (c === 'x' ? r : (r & 0x3 | 0x8)).toString(16);
  });
}
function withIdem(body) {
  return Object.assign({}, body || {}, { idempotencyKey: (body && body.idempotencyKey) || uuid() });
}

function request(method, path, data, opts) {
  opts = opts || {};
  const auth = opts.auth !== false;
  return new Promise((resolve, reject) => {
    const base = baseUrl();
    if (!base) {
      const err = new Error('服务地址未配置，请联系管理员');
      err.code = 'BASE_URL_NOT_CONFIGURED';
      reject(err);
      return;
    }
    const header = { 'content-type': 'application/json' };
    const token = getToken();
    if (auth && token) header['X-Token'] = token;
    wx.request({
      url: base + path,
      method,
      data: data || {},
      header,
      timeout: config.timeout,
      success(res) {
        const body = res.data || {};
        if (res.statusCode === 401 || body.code === 401) {
          if (!opts.silent401) goLogin();
          reject(new Error(body.message || '登录已失效，请重新登录'));
          return;
        }
        if (body.code === 0) { resolve(body.data); return; }
        const err = new Error(body.message || ('请求失败（' + (body.code || res.statusCode) + '）'));
        err.code = body.code; err.statusCode = res.statusCode;
        reject(err);
      },
      fail() { reject(new Error('网络连接失败，请检查网络后重试')); }
    });
  });
}
const get = (path, data, opts) => request('GET', path, data, opts);
const post = (path, data, opts) => request('POST', path, data, opts);
const enc = encodeURIComponent;

module.exports = {
  getToken, setToken, getUser, setUser, clearSession, ensureLogin,
  // 登录（统一认证接入前沿用现有医护登录；小程序内不保存口令）
  login: (loginName, password) => post('/api/staff/login', { loginName, password }, { auth: false, silent401: true }),
  // 工作台 / 排班 / 患者
  today: () => get('/api/staff/today'),
  schedule: (date) => get('/api/staff/schedule', date ? { date } : {}),
  patients: (q) => get('/api/staff/patients', q ? { q } : {}),
  patientDetail: (operId) => get('/api/staff/patients/' + enc(operId)),
  document: (operId, type) => get('/api/staff/patients/' + enc(operId) + '/documents/' + enc(type)),
  completeness: (operId) => get('/api/staff/patients/' + enc(operId) + '/completeness'),
  checks: (operId) => get('/api/staff/patients/' + enc(operId) + '/checks'),
  saveCheck: (operId, item, checked) => post('/api/staff/patients/' + enc(operId) + '/checks', { item, checked }),
  // 术前问卷审核
  questionnaire: (operId) => get('/api/staff/patients/' + enc(operId) + '/preop-questionnaire'),
  reviewQuestionnaire: (operId, status, comment) =>
    post('/api/staff/patients/' + enc(operId) + '/preop-questionnaire/review', { status, comment }),
  // 摘要草稿（确定性拼装，需医护审核，不构成医疗结论）
  generateSummary: (operId) => post('/api/staff/patients/' + enc(operId) + '/summary-draft', {}),
  summaryDraft: (operId) => get('/api/staff/patients/' + enc(operId) + '/summary-draft'),
  saveSummary: (operId, content) => post('/api/staff/patients/' + enc(operId) + '/summary-draft/save', { content }),
  reviewSummary: (operId, result, comment) =>
    post('/api/staff/patients/' + enc(operId) + '/summary-draft/review', { result, comment }),
  prepPublish: (operId) => get('/api/staff/patients/' + enc(operId) + '/prep-publish'),
  publishPrep: (operId, items) => post('/api/staff/patients/' + enc(operId) + '/prep-publish', withIdem({ items })),
  emergency: () => get('/api/staff/emergency'),
  myCases: () => get('/api/staff/my-cases'),
  events: (since) => get('/api/staff/events', since ? { since } : {}),
  batchAssignVisits: (operIds, assignee) =>
    post('/api/staff/visits/batch-assign', assignee ? { operIds, assignee } : { operIds }),
  // 统一待办
  notifications: () => get('/api/staff/notifications'),
  claimTask: (id) => post('/api/staff/notifications/' + enc(id) + '/claim', {}),
  transferTask: (id, toStaff) => post('/api/staff/notifications/' + enc(id) + '/transfer', { toStaff }),
  processTask: (id) => post('/api/staff/notifications/' + enc(id) + '/process', {}),
  // 术后访视
  visits: (status) => get('/api/staff/visits', { status: status || 'all' }),
  assignVisit: (operId, assignee) => post('/api/staff/visits/' + enc(operId) + '/assign', assignee ? { assignee } : {}),
  recordVisit: (operId, note, status) => post('/api/staff/visits/' + enc(operId) + '/record', { note, status }),
  // 交接班
  handovers: (box) => get('/api/staff/handovers', { box: box || 'in' }),
  createHandover: (req) => post('/api/staff/handovers', withIdem(req)),
  confirmHandover: (id) => post('/api/staff/handovers/' + enc(id) + '/confirm', {}),
  confirmHandoverItem: (id, index) => post('/api/staff/handovers/' + enc(id) + '/items/' + index + '/confirm', {}),
  // 咨询回复（非急诊通道）
  consultMessages: (status) => get('/api/staff/consult-messages', status && status !== 'all' ? { status } : {}),
  replyConsult: (id, reply) => post('/api/staff/consult-messages/' + enc(id) + '/reply', { reply }),
  transferConsult: (id, note) => post('/api/staff/consult-messages/' + enc(id) + '/transfer', note ? { note } : {}),
  resolveConsult: (id, note) => post('/api/staff/consult-messages/' + enc(id) + '/resolve', note ? { note } : {}),
  // A03 工作汇总 / A04 自然语言统计（模板与固定指标映射）
  workSummary: () => get('/api/staff/work-summary'),
  statsQuery: (question) => post('/api/staff/stats/query', { question }),
  // 质控与整改
  stats: (days) => get('/api/staff/stats', days ? { days } : {}),
  qualityIssues: (status) => get('/api/staff/quality-issues', status && status !== 'all' ? { status } : {}),
  createQualityIssue: (req) => post('/api/staff/quality-issues', withIdem(req)),
  rectifyQualityIssue: (id, note) => post('/api/staff/quality-issues/' + enc(id) + '/rectify', { note }),
  reviewQualityIssue: (id, result, comment) =>
    post('/api/staff/quality-issues/' + enc(id) + '/review', { result, comment }),
  // AI 知识检索与知识库管理（仅检索/整理，医疗判断由医护负责）
  knowledgeSearch: (q) => get('/api/staff/knowledge/search', { q }),
  knowledgeEntries: (status) => get('/api/staff/knowledge/entries', status && status !== 'all' ? { status } : {}),
  createKnowledgeEntry: (req) => post('/api/staff/knowledge/entries', withIdem(req)),
  reviewKnowledgeEntry: (id, result, comment) =>
    post('/api/staff/knowledge/entries/' + enc(id) + '/review', comment ? { result, comment } : { result }),
  // 医护 AI 草稿（仅生成草稿供人工确认，不自动发送/保存；mode=llm|template）
  aiPreopChecklist: (operId) => post('/api/staff/ai/preop-checklist', { operId }),
  aiHandoverDraft: (shift) => post('/api/staff/ai/handover-draft', shift ? { shift } : {}),
  aiConsultReplyDraft: (id) => post('/api/staff/consult-messages/' + enc(id) + '/ai-reply-draft', {}),
  aiQualityAnalysis: (days) => post('/api/staff/ai/quality-analysis', { days }),
  aiVisitStructure: (operId, text) => post('/api/staff/ai/visit-structure', { operId, text }),
  aiScheduleExplain: (date) => post('/api/staff/ai/schedule-explain', date ? { date } : {})
};
