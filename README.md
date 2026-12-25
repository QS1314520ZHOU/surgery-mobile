# 手术麻醉双端（病人端 + 医护端）

基于本地 MongoDB 手术麻醉数据（ORDB）的双端应用：患者/医护 **Angular 19.2 H5** + 两套原生微信小程序（患者 15 页、医护 12 页），后端 **Spring Boot 2.7.18（Java 15 语言级别，`--release 15`）**。部署到院内后再对接正式资质与统一认证。

## 目录

```
surgery-mobile/
├── server/          # Spring Boot BFF（读 ORDB / DataCenter，写 surgery_mobile 会话库）
├── web-patient/     # 病人端 Angular（绑定 / 我的手术 / 进度时间轴 / 宣教 / 消息）
├── web-staff/       # 医护端 Angular（工作台 / 排班 / 患者 / 待办 / 质控 / AI 草稿）
├── miniapp/         # 患者端原生小程序（15 页）
├── miniapp-staff/   # 医护端原生小程序（12 页）
├── docs/            # 实施状态 / 小程序 / 平台适配 / 本地测试 / 联调清单
└── screenshots/     # 页面验证截图
```

## 账号

### 医护端（与手麻系统同一套口令）
- 登录只认**工号 / 登录名**（不再支持姓名登录）；密码算法：`account.pwd = MD5(明文)` **32 位大写十六进制**（已接入校验），用各自手麻密码登录。
- 演示通道默认关闭，仅本地联调时经环境变量开启：`SURGERY_STAFF_DEMO_ENABLED=true` 且设置 `SURGERY_STAFF_DEMO_PASSWORD`（值只走环境变量，禁止写入仓库）。生产禁止开启。

### 病人端
- 绑定须填住院号 + 姓名 + **身份证后四位**：双端前端均必填；后端在 ORDB 有身份证号时强制后四位匹配，无身份证号的存量记录仅允许已校验验证码或微信已验证手机号兜底（演示码不算生产证明）。患者小程序支持微信手机号一键验证（`getPhoneNumber`，需企业认证主体）替代短信验证码，住院号/身份证后四位核对保留；H5 不支持此能力，保持短信流程。
- 短信验证码为可插拔适配层，不同医院选一家配置即可：`SMS_PROVIDER=aliyun|tencent|hospital|none`（阿里云短信/腾讯云短信/院内 HTTP 模板），签名、模板与密钥全部走环境变量（见 `docs/PLATFORM_ADAPTERS.md` §6 含各家开通步骤）。验证码生成/存储（只存哈希）/过期/限流/校验在自有库统一实现，发送前核对住院记录，失败如实 502、未配置 501。演示验证码默认关闭，仅本地联调经环境变量开启（`SURGERY_DEMO_SMS_ENABLED=true` + `SURGERY_MOCK_SMS_CODE`），真实 provider 优先于演示码。

## 本地启动

前置：本机 MongoDB `127.0.0.1:27017` 已有 ORDB 数据（或经 `MONGO_URI` / `MONGO_ORDB_URI` / `MONGO_APP_URI` 指定，账号密码只走环境变量）；JDK 17 或更新（工程按 Java 15 语言级别编译）；Maven；Node。本地联调如需演示通道，启动后端前另设上文演示环境变量（默认关闭，生产禁止）。会话有效期默认医护 12 小时（`SURGERY_STAFF_SESSION_TTL_HOURS`）、患者绑定 720 小时（`SURGERY_PATIENT_SESSION_TTL_HOURS`）。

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
| 病人端 | http://127.0.0.1:4200 | 住院号 + 姓名 + 身份证后四位绑定 |
| 医护端 | http://127.0.0.1:4201 | 工号 / 登录名 + 手麻密码 |


## API 摘要

- 患者：`POST /api/patient/sms/send`、`POST /api/patient/bind`、`POST /api/patient/unbind`、`GET /api/patient/profile`
- 患者手术：`GET /api/patient/surgeries`、`GET /api/patient/surgeries/progress?operId=`、`GET /api/patient/surgeries/consult?operId=`、`GET /api/patient/surgeries/waiting?operId=`、`GET /api/patient/surgeries/prep`、`POST /api/patient/surgeries/prep/ack`
- 患者服务：`GET /api/patient/education`、`GET /api/patient/messages`、`POST /api/patient/messages/{id}/read|ack`、`POST/GET /api/patient/surveys`、`GET /api/patient/surveys/tasks`、`POST/GET /api/patient/family-shares`、`POST /api/patient/family-shares/{shareToken}/revoke`、`GET /api/family/{shareToken}`、`POST/GET /api/patient/preop-questionnaire`、`POST/GET /api/patient/rehab-diary`、`POST/GET /api/patient/consult-messages`、`GET /api/patient/knowledge/search`、`GET /api/patient/events`
- 医护：`POST /api/staff/login`、`GET /api/staff/today|emergency|my-cases|schedule|patients|patients/{operId}|stats|work-summary|notifications|visits|handovers|consult-messages|quality-issues|knowledge/search|knowledge/entries|events`
- 医护患者：`GET/POST /api/staff/patients/{operId}/checks`、`GET .../documents/{mazuiDan|shuQianDan|fuSuDan|shuHouZhenTongPeiFang}`、`GET .../completeness`、`GET .../preop-questionnaire` + `POST .../preop-questionnaire/review`、`GET/POST .../prep-publish`、`POST .../summary-draft`、`GET .../summary-draft`、`POST .../summary-draft/save|review`
- 医护闭环：`POST /api/staff/notifications/{id}/claim|transfer|process`、`POST /api/staff/visits/{operId}/assign|record`、`POST /api/staff/visits/batch-assign`、`POST /api/staff/handovers`、`POST /api/staff/handovers/{id}/confirm`、`POST /api/staff/handovers/{id}/items/{index}/confirm`、`POST /api/staff/consult-messages/{id}/reply|transfer|resolve`、`POST /api/staff/quality-issues`、`POST /api/staff/quality-issues/{id}/rectify|review`、`POST /api/staff/knowledge/entries`、`POST /api/staff/knowledge/entries/{id}/review`、`POST /api/staff/stats/query`
- 医护 AI 草稿（6 项，见下）：`POST /api/staff/ai/preop-checklist|handover-draft|quality-analysis|visit-structure|schedule-explain`、`POST /api/staff/consult-messages/{id}/ai-reply-draft`
- 平台/通用：`GET /api/health`、`POST /api/app-help`、`GET /api/platform/config?app=patient|staff`、`POST /api/platform/wechat/login`、`POST /api/platform/wecom/login`、`POST /api/platform/dingtalk/login`（平台前端免登跳转尚未接入，见 docs）

鉴权：请求头 `X-Token`。病人 token 存 `surgery_mobile.bindings`，医护存 `staff_sessions`。

## 数据说明（只读生产）

- 手术/麻醉/文书/质控均只读查询 **ORDB**；进度节点映射 `operation.status` + `operFlowTimePojo` + `schedule.flag`。
- 绑定校验：`visitID` + 姓名 + 身份证后四位（前端必填、ORDB 有身份证号时后端强制匹配）+ 可选短信验证码/微信手机号（`SMS_CODE_REQUIRED=true` 可强制短信双因子）；短信通道按医院选阿里云/腾讯云/院内平台配置（见「账号」与 `docs/PLATFORM_ADAPTERS.md` §6）。
- **口令复用**：`StaffService` 用 `HandAnesPassword.matches` 校验 `MD5(明文)` 大写 hex，与手麻 `account.pwd` 一致；演示密码通道默认关闭，仅本地联调经环境变量开启。
- 不向生产库写入业务数据；ORDB/DataCenter 经代码层只读拦截（`ReadOnlyMongoTemplate`）且可经 `MONGO_ORDB_URI` 用只读账号、与自有库 `MONGO_APP_URI` 分离（上线仍须院方只读账号，不以代码拦截替代）。新增写入只进 `surgery_mobile`；自有库唯一/查询索引由后端启动与定时任务自动创建（可用 `surgery.mongo.indexes-enabled=false` 关闭、由 DBA 预建）。

## 构建

```powershell
cd server && mvn -DskipTests package
cd ../web-patient && node node_modules/@angular/cli/bin/ng.js build
cd ../web-staff && node node_modules/@angular/cli/bin/ng.js build
```

## 上线前（对接信息科）

1. 短信通道选型与参数（阿里云/腾讯云/院内平台，见 `docs/PLATFORM_ADAPTERS.md` §6）、HIS 取号、统一身份认证
2. 医疗类目资质与域名备案（若转小程序/H5 上线）  
3. 等保与审计、字段白名单复核  
4. 状态变更延迟实测（决定推送轮询/变更流）

## 移动端界面与 AI 功能

四端（患者/医护 H5 + 双端小程序）统一宿主系统配色：宝蓝主色 `#1e6fd9`、淡蓝表头、浅蓝灰底、白卡柔和阴影，底部导航/tabBar 与助手入口齐全；医护端支持按日期查看排班。

AI 功能清单（全部为「整理草稿/检索引用、人工确认」，不自动医疗决策、不自动发送/保存）：

- 双端助手知识问答（`POST /api/app-help`）：先检索知识库并带来源/审核状态，医疗问题（诊断/用药/麻醉方案等）拦截并引导联系医护。
- 医护 A02 摘要草稿（生成/保存/审核）、A03 工作事项汇总（`GET /api/staff/work-summary`）、A04 自然语言统计（`POST /api/staff/stats/query`，固定指标映射、不生成任意查询）。
- 医护新增 6 项 AI 草稿（H5 与医护小程序均已接页面入口）：术前核查清单 `POST /api/staff/ai/preop-checklist`、交接班草稿 `POST /api/staff/ai/handover-draft`、咨询回复草稿 `POST /api/staff/consult-messages/{id}/ai-reply-draft`、质控分析 `POST /api/staff/ai/quality-analysis`、访视记录结构化 `POST /api/staff/ai/visit-structure`、排班冲突解释 `POST /api/staff/ai/schedule-explain`。状态/计数/问题判定以规则为准，模型只能润色文案；草稿不落库，确认后走现有业务接口保存/发送。

默认不接模型：以上功能以确定性模板/检索/固定映射运行（`mode=template/retrieval/guide`）。如院内已部署 Ollama 或 OpenAI 兼容的本地/内网模型，可在启动后端前启用可选大模型层：

```powershell
$env:AI_ENABLED="true"
$env:AI_PROVIDER="ollama"            # 或 openai-compatible
$env:AI_BASE_URL="http://127.0.0.1:11434"
$env:AI_MODEL="qwen2.5:7b"
# $env:AI_API_KEY="..."              # 仅环境变量，不写仓库/日志
mvn spring-boot:run
```

其余配置：`AI_TIMEOUT_SECONDS`（默认 30）、`AI_ALLOW_EXTERNAL_ENDPOINT`（默认 false，`AI_BASE_URL` 为公网地址时默认拒绝启用，确经院方批准才设 true）。旧 `SURGERY_HELP_AI_ENABLED` / `SURGERY_HELP_MODEL` 仍兼容（固定本地 Ollama `127.0.0.1:11434`），新部署请用 `AI_*`。模型未配置/调用失败/输出校验不通过一律回退模板、检索与固定映射，不伪造模型结果。喂模型只喂必要脱敏字段，不喂姓名/住院号/身份证/电话；真实病历不得发往未经院方批准的外部模型服务。助手不提供医疗决策支持，请勿在助手中输入个人信息。上线前需完成院内模型评估、隐私审查和真实小程序平台适配。详见 `docs/IMPLEMENTATION_STATUS.md` 的 AI 章节。
