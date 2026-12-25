# 本地测试指南（无需医院环境）

小程序不需要医院环境就能测：微信开发者工具免费，本地后端 + 本地 Mongo 即可跑通业务；
只有订阅消息真实送达、正式 AppID、域名白名单需要院方参数。

## 1. 准备

- 微信开发者工具：https://developers.weixin.qq.com/miniprogram/dev/devtools/download.html （免费，个人微信扫码登录）
- 本地 MongoDB（已有 ORDB 演示库即可；连接可经 `MONGO_URI` / `MONGO_ORDB_URI` / `MONGO_APP_URI` 指定）与后端（JDK 17 或更新）：`cd server && mvn spring-boot:run`（端口 8080）
- 本地绑定/登录需先开演示通道（默认关闭，生产禁止）：启动后端前设置 `SURGERY_DEMO_SMS_ENABLED=true` + `SURGERY_MOCK_SMS_CODE=<自定演示码>`（患者绑定）、`SURGERY_STAFF_DEMO_ENABLED=true` + `SURGERY_STAFF_DEMO_PASSWORD=<自定演示密码>`（医护登录，仍须是 ORDB `account` 中可登录的工号/登录名）。不开演示通道时短信接口如实报 501、医护只能用手麻原口令。绑定还须填身份证后四位并与 ORDB 记录匹配。
- AI 功能本地默认模板/检索运行，无需模型即可测 6 项医护 AI 草稿与助手；如需测模型润色，另设 `AI_ENABLED=true` 等 `AI_*` 环境变量连本地 Ollama（见 README）。
- 测试数据：`server/seed_test_data.js` 与 `server/cleanup_test_data.js` **默认均为 dry-run**（只打印将写入/删除的数量）；真写/真删须显式 `APPLY=true`，且 seed 会直写 ORDB「联调」前缀数据，**禁止在生产库执行**

## 2. 导入小程序

1. 开发者工具「导入项目」，目录选仓库的 `miniapp/`（患者端）或 `miniapp-staff/`（医护端）
2. AppID：患者端 `project.config.json` 当前填一个 AppID、医护端为 `touristappid`（描述均注明占位、导入后替换为院方双端各自 AppID）。本地测试可改选「测试号」/游客模式，不需要医院 AppID；不要把本地改的 AppID 提交进仓库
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

- H5 双端：患者端 `cd web-patient && npm start`（默认 4200）；医护端须指定端口避免与患者端冲突：`cd web-staff && node node_modules/@angular/cli/bin/ng.js serve --port 4201 --host 127.0.0.1`。业务功能与小程序共用后端（`/api` 代理到 8080），可先验业务
- 后端单测：`cd server && mvn test`（微信/企微/钉钉/短信三家 provider 均为 mock HTTP，不真发、不连外网）
- 接口脚本：`server/flow_verify.ps1` 等联调脚本

## 5. 真实短信联调（可选，需自有通道参数）

短信适配层支持阿里云 / 腾讯云 / 院内 HTTP 三家，选一家填环境变量即可
（开通步骤与全部变量见 `docs/PLATFORM_ADAPTERS.md` §6），例如阿里云：

```powershell
$env:SMS_PROVIDER="aliyun"
$env:SMS_ALIYUN_ACCESS_KEY_ID="<RAM子账号AccessKeyId>"
$env:SMS_ALIYUN_ACCESS_KEY_SECRET="<RAM子账号AccessKeySecret>"
$env:SMS_ALIYUN_SIGN_NAME="<审核通过的签名>"
$env:SMS_ALIYUN_TEMPLATE_CODE="<审核通过的模板Code>"
cd server; mvn spring-boot:run
```

然后在患者 H5/小程序绑定页填演示库中真实存在的住院号+姓名+身份证后四位
与自己的手机号，点「获取验证码」应收到真实短信，填码绑定成功；
再验错误码、60 秒内重发（429）、过期码。注意：发送按条计费，
本地联调不要用生产签名模板群发；密钥只放本机环境变量，不要写进仓库/聊天。
不配 `SMS_PROVIDER`（默认 none）时短信接口如实 501，本地绑定走演示码。

## 6. 报错发回

开发者工具 Console 报错截图、Network 请求/响应、页面截图发回即可定位；
常见问题：域名校验未关、baseUrl 未改、后端未启动、Mongo 未连、演示通道环境变量未开（短信 501/医护演示密码不生效）、绑定身份证后四位与演示库记录不匹配。
