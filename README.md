# 手术麻醉双端（病人端 + 医护端）

基于本地 MongoDB 手术麻醉数据（ORDB）的移动端 Web 应用：**Angular 19 + TypeScript** 前端，**Java 15（Spring Boot 2.7，`--release 15`）** 后端。移动优先页面，可直接用手机浏览器/后续包壳访问；部署到院内后再对接正式资质与统一认证。

## 目录

```
surgery-mobile/
├── server/          # Spring Boot BFF（读 ORDB / DataCenter，写 surgery_mobile 会话库）
├── web-patient/     # 病人端 Angular（绑定 / 我的手术 / 进度时间轴 / 宣教 / 消息）
├── web-staff/       # 医护端 Angular（登录 / 今日排班 / 患者 / 文书只读 / 质控看板）
├── screenshots/     # 页面验证截图
└── 手术麻醉双端小程序计划.md  # 上级规划文档（同目录上移见会话根）
```

## 账号

### 医护端（与手麻系统同一套口令）
- 密码算法：`account.pwd = MD5(明文)` **32 位大写十六进制**（已接入校验）
- 演示账号：姓名 **黄勇智**（骨科·医生）/ 密码 **`123456`**（库内默认口令）
- 也可用工号 `64df237d4400cd0007efe0b2` 登录
- 其他账号用各自手麻密码即可；本地仍保留 `demo1234` 作联调后门（`application.yml` 可关）

### 病人端
- 住院号 `2610187042`，姓名 `陈桂第`，身份证后四位 `774X`，验证码 `123456`（点获取自动填）
- 或直接 `?token=<绑定返回的token>`

## 本地启动

前置：本机 MongoDB `127.0.0.1:27017` 已有 ORDB 数据；JDK（本机为 27，工程按 Java 15 编译）；Maven；Node。

```powershell
# 1. 后端（端口 8080）
cd server
mvn spring-boot:run

# 2. 病人端（4200，代理 /api → 8080）
cd ../web-patient
node node_modules/@angular/cli/bin/ng.js serve --port 4200 --host 127.0.0.1

# 3. 医护端（4201）
cd ../web-staff
node node_modules/@angular/cli/bin/ng.js serve --port 4201 --host 127.0.0.1
```

访问：

| 端 | URL | 账号 |
|---|---|---|
| 病人端 | http://127.0.0.1:4200 | 住院号 `2610187042` / 陈桂第 / `774X` / 验证码 `123456` |
| 医护端 | http://127.0.0.1:4201 | **黄勇智** / **`123456`**（手麻 MD5 口令，实测通过） |

演示会话也可用 `?token=<token>` 注入（登录接口返回值）。

## API 摘要

- `POST /api/patient/sms/send`、`POST /api/patient/bind`
- `GET /api/patient/surgeries`、`GET /api/patient/surgeries/progress?operId=`
- `GET /api/patient/education`、`GET /api/patient/messages`
- `POST /api/staff/login`
- `GET /api/staff/schedule?date=YYYY-MM-DD`
- `GET /api/staff/patients?q=`、`GET /api/staff/patients/{operId}`
- `GET /api/staff/patients/{operId}/documents/{mazuiDan|shuQianDan|fuSuDan|shuHouZhenTongPeiFang}`
- `GET /api/staff/stats`、`GET /api/health`

鉴权：请求头 `X-Token`（或 query `token`）。病人 token 存 `surgery_mobile.bindings`，医护存 `staff_sessions`。

## 数据说明（只读生产）

- 手术/麻醉/文书/质控均只读查询 **ORDB**；进度节点映射 `operation.status` + `operFlowTimePojo` + `schedule.flag`。
- 绑定校验：`visitID` + 姓名 + 身份证后四位；**手机号 Mongo 内为空**，演示环境不发真实短信（返回固定码 `123456`）；生产需 HIS 实时取号 + 短信通道。
- **口令复用**：`StaffService` 用 `HandAnesPassword.matches` 校验 `MD5(明文)` 大写 hex，与手麻 `account.pwd` 一致；`demo1234` 仅作本地联调后门。
- 不向生产库写入业务数据；仅 `surgery_mobile` 库写会话/绑定。

## 构建

```powershell
cd server && mvn -DskipTests package
cd ../web-patient && node node_modules/@angular/cli/bin/ng build
cd ../web-staff && node node_modules/@angular/cli/bin/ng build
```

## 上线前（对接信息科）

1. HIS 取号/短信接口、统一身份认证  
2. 医疗类目资质与域名备案（若转小程序/H5 上线）  
3. 等保与审计、字段白名单复核  
4. 状态变更延迟实测（决定推送轮询/变更流）

## 移动端界面与应用助手

患者端和医护端继续使用 Angular 移动网页结构，可作为后续小程序开发的界面与接口参考。首页采用统一的蓝绿色视觉、底部导航和助手入口。医护端支持按日期查看排班。

应用助手用于查找小程序功能。默认显示功能指南。若院内已部署 Ollama，可在启动后端前启用本机模型：

```powershell
$env:SURGERY_HELP_AI_ENABLED="true"
$env:SURGERY_HELP_MODEL="qwen2.5:7b"
mvn spring-boot:run
```

模型服务地址固定为后端所在机器的 `127.0.0.1:11434`。模型需提前在该机器部署。服务不可用时页面会显示功能指南。助手只接收用户输入的功能问题，不主动读取或发送病历。请勿输入个人信息。上线前需完成院内模型评估、隐私审查和真实小程序平台适配。助手不提供医疗决策支持。
