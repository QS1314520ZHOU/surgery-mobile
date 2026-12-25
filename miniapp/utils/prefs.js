// 本地偏好：字号档位持久化（standard/large/xlarge），页面根节点加对应 class 生效
const KEY = 'font_scale';
function getFontScale() {
  try { const v = wx.getStorageSync(KEY); return ['large', 'xlarge'].includes(v) ? v : 'standard'; }
  catch (e) { return 'standard'; }
}
function setFontScale(v) { try { wx.setStorageSync(KEY, v); return true; } catch (e) { return false; } }
function fontClass() { const v = getFontScale(); return v === 'standard' ? '' : 'font-' + v; }
// 会话结束/新患者绑定时清掉本机患者数据（咨询草稿、准备备忘、首页所选手术、
// 微信绑定票据），避免同一设备下一位患者看到上一位的内容。字号偏好保留。
function clearPatientLocal() {
  try {
    const keys = (wx.getStorageInfoSync() || {}).keys || [];
    keys.forEach(k => {
      if (k === 'consult_draft' || k === 'home_oper_id' || k === 'wechat_bind_ticket'
        || k.indexOf('prep_memo_') === 0 || k.indexOf('prep_acked_version_') === 0) {
        try { wx.removeStorageSync(k); } catch (e) { /* 单个失败不阻断 */ }
      }
    });
  } catch (e) { /* 存储不可用时不阻断解绑/绑定流程 */ }
}
module.exports = { getFontScale, setFontScale, fontClass, clearPatientLocal };
