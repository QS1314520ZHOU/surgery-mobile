// 环境配置：baseUrl 为占位，联调/上线前替换为院方备案 HTTPS 域名（BFF 地址），
// 并在微信公众平台配置 request 合法域名。不要把密钥写进小程序包体。
module.exports = {
  baseUrl: 'https://your-hospital-domain.example.com',
  // 开发期可在微信开发者工具勾选「不校验合法域名」连本地/测试环境，
  // 或用 wx.setStorageSync('api_base_url', 'http://127.0.0.1:8080') 临时覆盖。
  timeout: 15000,
  // wx.showModal confirmColor 等 JS 侧颜色，与 app.wxss 的 --blue/--danger 保持同值
  colors: { primary: '#1e6fd9', danger: '#d93025' }
};
