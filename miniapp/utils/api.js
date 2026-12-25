// 请求封装：token 存储、X-Token 头、业务码处理、401 跳绑定（家属公开接口除外）
const config = require('./config');
const fmt = require('./format');
const TOKEN_KEY = 'patient_token';

function baseUrl() {
  try {
    const override = String(wx.getStorageSync('api_base_url') || '').trim().replace(/\/+$/, '');
    // 开发覆盖仅接受 https 或本机 http，拒绝把 token 发往明文/任意地址
    if (/^https:\/\/[^\s/]+/.test(override) || /^http:\/\/(127\.0\.0\.1|localhost)(:\d+)?$/.test(override)) return override;
  } catch (e) { /* 存储不可用时用默认地址 */ }
  const configured = String(config.baseUrl || '').trim().replace(/\/+$/, '');
  // 未配置或仍是占位域名时返回空，request 如实报错，不向占位地址发请求
  if (!configured || /example\.com/i.test(configured)) return '';
  return configured;
}
function getToken() { try { return wx.getStorageSync(TOKEN_KEY) || ''; } catch (e) { return ''; } }
function setToken(t) { try { wx.setStorageSync(TOKEN_KEY, t || ''); return true; } catch (e) { return false; } }
function clearToken() { try { wx.removeStorageSync(TOKEN_KEY); } catch (e) {} }

let redirecting = false;
function goBind() {
  if (redirecting) return;
  redirecting = true;
  clearToken();
  wx.reLaunch({ url: '/pages/bind/index', complete: () => { redirecting = false; } });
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
  const isFamilyPublic = path.indexOf('/api/family/') === 0;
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
    if (auth && token && !isFamilyPublic) header['X-Token'] = token;
    wx.request({
      url: base + path,
      method,
      data: data || {},
      header,
      timeout: config.timeout,
      success(res) {
        const body = res.data || {};
        if (res.statusCode === 401 || body.code === 401) {
          if (!isFamilyPublic && !opts.silent401) goBind();
          reject(new Error(fmt.fmtText(body.message) || '登录已失效，请重新绑定'));
          return;
        }
        if (body.code === 0) { resolve(body.data); return; }
        const err = new Error(fmt.fmtText(body.message) || ('请求失败（' + (body.code || res.statusCode) + '）'));
        err.code = body.code; err.statusCode = res.statusCode;
        reject(err);
      },
      fail(err) {
        reject(new Error('网络连接失败，请检查网络后重试'));
      }
    });
  });
}

const get = (path, data, opts) => request('GET', path, data, opts);
const post = (path, data, opts) => request('POST', path, data, opts);

module.exports = {
  getToken, setToken, clearToken,
  // 绑定
  sendSms: (req) => post('/api/patient/sms/send', req, { auth: false, silent401: true }),
  // 微信手机号快速验证：getPhoneNumber 的 code 换手机号+一次性票据（绑定时核销免短信）
  wechatPhone: (code) => post('/api/platform/wechat/phone', { code }, { auth: false, silent401: true }),
  bind: (req) => post('/api/patient/bind', req, { auth: false, silent401: true }),
  unbind: () => post('/api/patient/unbind', {}),
  profile: () => get('/api/patient/profile'),
  // 手术与进度
  surgeries: () => get('/api/patient/surgeries'),
  progress: (operId) => get('/api/patient/surgeries/progress', { operId }),
  prep: (operId) => get('/api/patient/surgeries/prep', { operId }),
  ackPrep: (operId, contentVersion, publishedVersion) => post('/api/patient/surgeries/prep/ack',
    publishedVersion == null ? { operId, contentVersion } : { operId, contentVersion, publishedVersion }),
  // 宣教与知识
  education: (stage) => get('/api/patient/education', { stage: stage || 'all' }),
  // 消息
  messages: () => get('/api/patient/messages'),
  markMessageRead: (id) => post('/api/patient/messages/' + encodeURIComponent(id) + '/read', {}),
  ackMessage: (id) => post('/api/patient/messages/' + encodeURIComponent(id) + '/ack', {}),
  // 家属授权与只读
  familyShares: () => get('/api/patient/family-shares'),
  createFamilyShare: (req) => post('/api/patient/family-shares', withIdem(req)),
  revokeFamilyShare: (shareToken) => post('/api/patient/family-shares/' + encodeURIComponent(shareToken) + '/revoke', {}),
  familyView: (shareToken) => get('/api/family/' + encodeURIComponent(shareToken), {}, { auth: false, silent401: true }),
  // 咨询留言
  consultMessages: () => get('/api/patient/consult-messages'),
  submitConsultMessage: (content, operId, idempotencyKey) => post('/api/patient/consult-messages', withIdem(operId ? { content, operId, idempotencyKey } : { content, idempotencyKey })),
  // 术前问卷 / 随访 / 康复日记 / 知识问答
  preopQuestionnaire: (operId) => get('/api/patient/preop-questionnaire', operId ? { operId } : {}),
  submitPreopQuestionnaire: (operId, answers, idempotencyKey) => post('/api/patient/preop-questionnaire', withIdem({ operId, answers, idempotencyKey })),
  surveyTasks: () => get('/api/patient/surveys/tasks'),
  surveys: () => get('/api/patient/surveys'),
  submitSurvey: (payload) => post('/api/patient/surveys', withIdem(payload)),
  rehabDiary: (operId) => get('/api/patient/rehab-diary', { operId }),
  submitRehabDiary: (entry) => post('/api/patient/rehab-diary', withIdem(entry)),
  appHelp: (question) => post('/api/app-help', { question, role: 'patient' }),
  events: (since) => get('/api/patient/events', since ? { since } : {}),
  // 平台配置（订阅消息是否开通）
  platformConfig: () => get('/api/platform/config', {}, { auth: false, silent401: true })
};
