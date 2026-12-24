// 手术麻醉患者端小程序入口
const api = require('./utils/api');

App({
  globalData: { userInfo: null },
  onLaunch() {
    // 已绑定则直接进首页（tabBar 首页为默认页）；未绑定由首页引导去绑定页。
    // 家属分享页免绑定，不在此拦截。
  },
  onShow() {},
  // 供页面判断登录态
  hasToken() { return !!api.getToken(); }
});
