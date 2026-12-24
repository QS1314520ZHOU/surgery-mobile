// 手术麻醉医护端小程序入口（与患者端 miniapp/ 共用后端、独立 AppID）
const api = require('./utils/api');
App({
  globalData: { user: null },
  onLaunch() {
    // 未登录由各 tab 页 onShow 引导去登录页；不在此拦截，避免冷启动闪跳。
    this.globalData.user = api.getUser();
  },
  onShow() {},
  hasToken() { return !!api.getToken(); }
});
