# 手术麻醉患者端微信小程序（原生）

患者端优先的原生小程序工程，与移动网页共用同一套后端 `/api/**`。
视觉沿用深海军蓝 + 临床蓝 + 薄荷绿。医护端小程序尚未建（见 `../docs/MINIPROGRAM.md`）。

## 快速开始
1. 微信开发者工具导入本目录（`miniapp/`）。
2. `project.config.json` 中 `appid` 为占位 `touristappid`，替换为院方 AppID。
3. `utils/config.js` 中 `baseUrl` 替换为院方备案 HTTPS 域名（BFF 地址）；
   开发期可勾选「不校验合法域名」或用本地存储 `api_base_url` 覆盖连测试环境。
4. 真机预览前在微信公众平台配置 request 合法域名。

详细步骤、域名白名单与验收清单见 `../docs/MINIPROGRAM.md`。
注意：本工程尚未在微信开发者工具/真机实测，订阅消息与微信登录需院方配置后联调。
