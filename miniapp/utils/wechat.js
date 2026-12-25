// 微信登录接入（患者端）：wx.login 取一次性 code 换后端会话/绑定票据。
// - 已微信绑定：后端直接返回会话 token，免住院号绑定。
// - 未绑定：返回一次性 bindTicket（10 分钟），绑定页提交时带上，
//   后端写 wechat_bindings，之后可免密登录并接收订阅消息。
// - 未启用/未配置（501）或任何失败：静默返回 null，走原住院号绑定，不阻断。
const config = require('./config');
const TICKET_KEY = 'wechat_bind_ticket';

function baseUrl() {
  try {
    const override = String(wx.getStorageSync('api_base_url') || '').trim().replace(/\/+$/, '');
    if (/^https:\/\//.test(override)
      || /^http:\/\/(127\.0\.0\.1|localhost)(:\d+)?(\/|$)/.test(override)) return override;
  } catch (e) { /* 存储不可用时用默认地址 */ }
  const configured = String(config.baseUrl || '').trim().replace(/\/+$/, '');
  if (!configured || /example\.com/i.test(configured)) return '';
  return configured;
}

/** 尝试微信登录；永不 reject。返回 {token} / {bindTicket} / null。 */
function tryWechatLogin() {
  return new Promise(resolve => {
    const base = baseUrl();
    if (!base || typeof wx.login !== 'function') { resolve(null); return; }
    wx.login({
      success: r => {
        if (!r || !r.code) { resolve(null); return; }
        wx.request({
          url: base + '/api/platform/wechat/login',
          method: 'POST',
          data: { code: r.code, app: 'patient' },
          header: { 'content-type': 'application/json' },
          timeout: config.timeout,
          success: res => {
            const body = (res && res.data) || {};
            if (body.code !== 0 || !body.data) { resolve(null); return; }
            const d = body.data;
            if (d.token) { resolve({ token: d.token }); return; }
            if (d.needBind && d.bindTicket) {
              try {
                wx.setStorageSync(TICKET_KEY, {
                  ticket: d.bindTicket,
                  expiresAt: Date.now() + (Number(d.expiresInSeconds) || 600) * 1000
                });
              } catch (e) { /* 票据存不下则本次不绑微信，不阻断住院号绑定 */ }
              resolve({ bindTicket: d.bindTicket });
              return;
            }
            resolve(null);
          },
          fail: () => resolve(null)
        });
      },
      fail: () => resolve(null)
    });
  });
}

/** 取未过期的绑定票据（无/过期返回 '' 并清理）。 */
function pendingBindTicket() {
  try {
    const v = wx.getStorageSync(TICKET_KEY);
    if (v && v.ticket && Number(v.expiresAt) > Date.now()) return v.ticket;
    if (v) wx.removeStorageSync(TICKET_KEY);
  } catch (e) { /* 忽略 */ }
  return '';
}

function clearBindTicket() {
  try { wx.removeStorageSync(TICKET_KEY); } catch (e) { /* 忽略 */ }
}

module.exports = { tryWechatLogin, pendingBindTicket, clearBindTicket };
