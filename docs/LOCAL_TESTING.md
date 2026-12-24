# 本地测试指南（无需医院环境）

小程序不需要医院环境就能测：微信开发者工具免费，本地后端 + 本地 Mongo 即可跑通业务；
只有订阅消息真实送达、正式 AppID、域名白名单需要院方参数。

## 1. 准备

- 微信开发者工具：https://developers.weixin.qq.com/miniprogram/dev/devtools/download.html （免费，个人微信扫码登录）
- 本地 MongoDB（已有 ORDB 演示库即可）与后端：`cd server && mvn spring-boot:run`（端口 8080）
- 测试数据：`server/seed_test_data.js` 写入联调数据，`server/cleanup_test_data.js` 默认 dry-run 清理

## 2. 导入小程序

1. 开发者工具「导入项目」，目录选仓库的 `miniapp/`（患者端）或 `miniapp-staff/`（医护端）
2. AppID 选「测试号」或使用占位 `touristappid`，不需要医院 AppID
3. 详情 → 本地设置 → 勾选「不校验合法域名、web-view（业务域名）、TLS 版本以及 HTTPS 证书」
4. 把 `utils/config.js` 的 `baseUrl` 临时改成 `http://127.0.0.1:8080`
   （或在调试器 Console 执行 `wx.setStorageSync('api_base_url','http://127.0.0.1:8080')` 后重新编译，不要把本地地址提交进仓库）

## 3. 能测什么 / 不能测什么

| 能力 | 本地可测 | 说明 |
|---|---|---|
| 页面渲染、跳转、表单 | ✅ 模拟器 | 15 页患者端 + 12 页医护端 |
| 接口联调（绑定/排班/待办/问卷等） | ✅ | 连本地后端 + 演示库 |
| 家属分享链接页 | ✅ | token 参数打开 family 页 |
| 真机预览 | ⚠️ 需测试号 | 测试号可扫码预览，能力受限 |
| 微信登录换 openid | ❌ | 需真实 AppID/AppSecret，本地走绑定/口令登录 |
| 订阅消息送达 | ❌ | 需真实 AppID + 模板，后端已实现、填环境变量即联调 |
| 企业微信/钉钉免登与推送 | ❌ | 需企业管理员建应用给参数 |

## 4. 不装开发者工具的替代

- H5 双端：`web-patient` / `web-staff` 本地 `npm start`，业务功能与小程序共用后端，可先验业务
- 后端单测：`cd server && mvn test`（微信/企微/钉钉均为 mock，不连外网）
- 接口脚本：`server/flow_verify.ps1` 等联调脚本

## 5. 报错发回

开发者工具 Console 报错截图、Network 请求/响应、页面截图发回即可定位；
常见问题：域名校验未关、baseUrl 未改、后端未启动、Mongo 未连。
