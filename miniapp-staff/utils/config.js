// 环境配置：baseUrl 默认未配置（空），请求会如实报「服务地址未配置」，
// 不向占位域名发请求。联调/上线前替换为院方备案 HTTPS 域名（BFF 地址，与患者端共用），
// 并在微信公众平台配置 request 合法域名。不要把密钥写进小程序包体。
module.exports = {
  baseUrl: '',
  // 本地联调：微信开发者工具勾选「不校验合法域名」（只写本地私有配置），
  // 并用 wx.setStorageSync('api_base_url', 'http://127.0.0.1:8080') 临时覆盖。
  timeout: 15000,
  // wx.showModal confirmColor 需色值字面量，集中于此与 app.wxss token 对齐（--blue/--danger）
  confirmColor: '#1e6fd9',
  dangerColor: '#d93025'
};
