// 本地偏好：字号档位持久化（standard/large/xlarge），页面根节点加对应 class 生效
const KEY = 'font_scale';
function getFontScale() {
  try { const v = wx.getStorageSync(KEY); return ['large', 'xlarge'].includes(v) ? v : 'standard'; }
  catch (e) { return 'standard'; }
}
function setFontScale(v) { try { wx.setStorageSync(KEY, v); return true; } catch (e) { return false; } }
function fontClass() { const v = getFontScale(); return v === 'standard' ? '' : 'font-' + v; }
module.exports = { getFontScale, setFontScale, fontClass };
