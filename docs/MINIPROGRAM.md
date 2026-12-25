# 微信小程序适配准备（第四阶段）

更新：2026-12-25。微信登录、手机号快速验证与订阅消息发送**已实现**（配置驱动），
但尚未用真实 AppID/AppSecret/模板联调：未配置前登录接口返回业务码 501，
不调用微信接口、不伪造 openid、不伪造发送成功。填入院方参数后按 §8 联调。
既有建设背景见 `docs/手术麻醉双端小程序计划.md`。
医护端企业微信/钉钉工作台适配（免登+消息推送）见 `docs/PLATFORM_ADAPTERS.md`。

## 1. 现状与边界

| 事项 | 状态 |
|---|---|
| 后端业务接口（患者/医护/家属/交接班） | 已有，移动网页与小程序共用同一套 `/api/**` |
| `GET /api/platform/config?app=patient\|staff` | 已实现：按端返回 `wechatMiniEnabled/enabled`（开关且密钥齐全才为 true）、`configured`、`subscribeTemplates`、`note`，不返回 AppSecret/AppID |
| `POST /api/platform/wechat/login {code,app}` | 已实现：`jscode2session` 换 openid 查 `wechat_bindings`，已绑定返回现有会话 token，未绑定返回 `needBind+bindTicket`（10 分钟一次性）；未启用/缺密钥返回 501，微信 errcode 返回 502 |
| `POST /api/platform/wechat/phone {code}` | 已实现（仅患者端）：`getPhoneNumber` 的 code 经 `wxa/business/getuserphonenumber`（patient 配置 + access_token 缓存）换手机号，返回 `{phoneNumber,maskedPhone,phoneVerified,phoneTicket,expiresInSeconds}`；绑定带 `phoneTicket` 服务端核销后免短信验证码，住院号/姓名/身份证后四位仍核对。未启用/缺密钥 501、微信 errcode 502、限流 429（单来源 30 次/10 分钟、全局 600 次/10 分钟，换取按次计费）。**需企业认证主体**才有接口权限；H5 无此能力，保持短信/身份证后四位流程 |
| 小程序前端工程 | 患者端原生工程已建 `miniapp/`（15 页）、医护端原生工程已建 `miniapp-staff/`（12 页）；患者端 `project.config.json` 已填患者端 AppID、医护端为 `touristappid` 占位（上线填独立 AppID），未在开发者工具/真机实测 |
| 订阅消息发送 | 后端已实现（access_token 缓存、发送、失败记 `wechat_send_logs`）；留言回复已接入触发，排班变更/随访为服务方法待模板字段确认后接触发；真实送达待模板与真机联调 |
| 微信支付/医保等 | 不在本项目范围 |

配置项（`server/src/main/resources/application.yml` 的 `platform.wechat.patient/staff`，
密钥仅环境变量注入，禁止写仓库；旧 `WECHAT_MINI_*` 作为患者端回退兼容）：

| 环境变量 | 说明 |
|---|---|
| `WECHAT_PATIENT_ENABLED` / `WECHAT_STAFF_ENABLED` | 双端开关（默认 false） |
| `WECHAT_PATIENT_APP_ID` / `WECHAT_STAFF_APP_ID` | 双端 AppID |
| `WECHAT_PATIENT_APP_SECRET` / `WECHAT_STAFF_APP_SECRET` | 双端 AppSecret（仅服务端） |
| `WECHAT_PATIENT_SUBSCRIBE_TEMPLATES` / `WECHAT_STAFF_SUBSCRIBE_TEMPLATES` | 模板 ID 列表逗号分隔（前端授权用） |
| `WECHAT_PATIENT_TEMPLATE_CONSULT_REPLY` | 留言回复模板 ID |
| `WECHAT_PATIENT_TEMPLATE_SCHEDULE_CHANGE` | 排班变更模板 ID |
| `WECHAT_PATIENT_TEMPLATE_FOLLOWUP` | 随访提醒模板 ID |
| `WECHAT_STAFF_TEMPLATE_CONSULT_REPLY` / `WECHAT_STAFF_TEMPLATE_SCHEDULE_CHANGE` / `WECHAT_STAFF_TEMPLATE_FOLLOWUP` | 医护端分场景模板 ID（配置已读入，当前无医护端订阅发送触发点） |

模板字段名映射集中在后端 `WechatTemplates`（thing1/time2 等为占位口径），
**必须按院方实际选用模板的字段逐项核对后调整**，否则微信返回 errcode 47003。

## 2. 页面映射表

建议患者端、医护端为**两个小程序**（主体可同为医院，AppID 分开），避免医护功能暴露给患者包体；
家属只读页放在患者端小程序内，以分享路径进入。tabBar 与现有底部导航保持一致。

### 患者端小程序

| 现有路由（web-patient） | 小程序页面（实际路径） | tabBar | 说明 |
|---|---|---|---|
| `/bind` | `pages/bind/index` | 否 | 绑定住院号+姓名+身份证后四位；小程序登录后仍需绑定校验（见 §3） |
| `/` 首页 | `pages/home/index` | 是（首页） | 当前阶段/下一步/未读置顶 |
| `/surgeries` | `pages/surgeries/index` | 是（手术） | 手术列表 |
| `/progress/:operId` | `pages/progress/index?operId=` | 否 | 进度时间轴，onShow 刷新 |
| `/consult/:operId`（术前访视摘要） | 无独立页 | 否 | 小程序 `pages/consult/index` 是咨询留言（对应 H5 `/consult-messages`），勿混淆 |
| `/waiting/:operId`（家属等候） | 无独立页 | 否 | 由进度页/家属页覆盖 |
| `/messages` | `pages/messages/index` | 是（消息） | 已读/未读与确认回执，tabBar 角标用未读数 |
| `/settings` | `pages/profile/index` | 是（我的） | 绑定状态/大字号（标准/大字/特大字）/订阅入口/解绑 |
| `/education` | `pages/education/index` | 否 | 分阶段宣教 |
| （H5 首页准备区） | `pages/prep/index` | 否 | 术前准备确认 |
| `/preop-questionnaire` | `pages/questionnaire/index` | 否 | 术前问卷自报 |
| `/survey` | `pages/followup/index` | 否 | 随访任务与问卷 |
| `/rehab-diary` | `pages/diary/index` | 否 | 康复日记 |
| `/consult-messages` | `pages/consult/index` | 否 | 咨询留言（非急诊通道） |
| `/assistant` | `pages/assistant/index` | 否 | 智能问答与来源引用 |
| `/family-shares` | `pages/family-manage/index` | 否 | 家属授权管理（创建/撤销） |
| `/family/:token` | `pages/family/index?token=` | 否 | 家属脱敏只读，分享卡片落地页，免绑定 |

### 医护端小程序（已建 `miniapp-staff/`，见 §10）

| 现有路由（web-staff） | 小程序页面（实际路径） | tabBar | 说明 |
|---|---|---|---|
| `/login` | `pages/login/index` | 否 | 统一认证接入前沿用现有登录；小程序内不保存口令 |
| `/` 工作台 | `pages/dashboard/index` | 是（工作台） | 今日概览/下一台/待办数/快捷入口 |
| `/schedule` | `pages/schedule/index` | 是（排班） | 手术间分组、时间轴简化版、重叠/间隔提示 + AI 排班冲突解释 |
| `/patients` | `pages/patients/index` | 是（患者） | 患者查询 |
| `/patients/:operId` | `pages/patient-detail/index?operId=` | 否 | 基本信息/完整性/核查/文书/问卷审核/摘要草稿审核 + AI 术前核查清单、AI 访视结构化 |
| `/emergency`、`/my-cases` | 无独立页 | 否 | 由工作台覆盖（后端 `/api/staff/emergency`、`/api/staff/my-cases` 已有） |
| `/notifications` | `pages/tasks/index` | 是（消息） | 统一待办筛选/认领/转交/处理，tabBar 角标用 pendingCount |
| `/visits` | `pages/visits/index` | 否 | 随访任务与访视记录（分配/记录/完成/退回） |
| `/handover` | `pages/handover/index` | 否 | 收到的/发出的/全部、新建、逐项确认 + AI 交接班草稿 |
| `/consult-messages` | `pages/consult/index` | 否 | 咨询回复（非急诊通道提示）+ AI 回复草稿 |
| `/stats` | `pages/quality/index` | 否 | 质控指标（分子/分母）、整改登记/复核 + AI 质控分析 |
| `/assistant` | `pages/assistant/index` | 否 | 知识检索引用、新建条目、审核 |
| 我的 | `pages/profile/index` | 是（我的） | 账号信息/快捷入口/退出登录 |

## 3. 登录与手机号验证流程（已接线，待真实参数联调）

现状：患者小程序绑定页已接 `wx.login()`（`utils/wechat.js`，已绑定免密进首页、
未绑定存 bindTicket 随绑定提交，未开通静默走原表单）与手机号快速验证
（`open-type=getPhoneNumber` 按钮）；医护小程序仍走工号口令登录，未接 `wx.login`。
患者端「我的」页已有订阅授权入口，医护端无订阅入口。

### 患者端

1. 小程序启动 `wx.login()` 取一次性 `code`，POST `/api/platform/wechat/login {code, app:'patient'}`。
2. 后端以该端 AppID/AppSecret 调微信 `jscode2session` 换 `openid`；`session_key` 不下发、不落库、不写日志。
3. 后端查自有库 `wechat_bindings`（`app, openid, visitID/staffId, status, boundAt`）：
   - 已绑定 → 复用现有会话机制发 token（患者 `bindings` / 医护 `staff_sessions`），返回 `{needBind:false, token, profile|user}`；
   - 未绑定 → 返回 `{needBind:true, bindTicket, expiresInSeconds:600}`，前端进绑定页走现有住院号 + 短信校验，
     `POST /api/patient/bind` 带 `bindTicket`，成功后后端校验一次性票据（服务端只存哈希）并写 `wechat_bindings`，
     响应带 `wechatBound`。医护端同理：`POST /api/staff/login` 带 `bindTicket` 绑定 `staffId`
     （未接统一认证前的过渡方案，见下）。
4. 患者解绑同步删除 `wechat_bindings` 并写审计；同一 openid/主体重新绑定会失效旧绑定防串号。
5. `code` 一次性、短时效；后端不记录 `code`/`session_key`/AppSecret/access_token 明文日志。

### 手机号快速验证（患者端，替代短信验证码）

1. 绑定页点「微信手机号一键验证」（`open-type=getPhoneNumber`），用户授权后
   前端拿一次性 `code` 调 `POST /api/platform/wechat/phone`。
2. 后端用 patient 配置的 access_token 调微信 `getuserphonenumber` 换手机号，
   返回手机号（前端回填、界面显脱敏号）+ 一次性 `phoneTicket`（10 分钟，
   服务端 `wechat_phone_tickets` 只存哈希与脱敏号，全文不落库不进日志）。
3. 绑定提交带 `phoneTicket`：服务端原子核销才算已验证并免短信验证码；
   前端自报手机号/已验证标记不采信。住院号/姓名/身份证后四位核对保留
   （ORDB 有身份证号时后四位强制匹配）；无身份证号存量记录可用已验证
   手机号兜底（只证明号码归属、未与 ORDB 联系电话比对，字段口径待院方
   确认后加比对）。绑定身份核对失败时票据退回，改对信息可重试不重复计费。
4. 未启用/缺密钥（501）、未企业认证、用户拒绝授权、换取失败（502）或
   超限流（429）时如实提示，短信验证码表单保持可用作回退。
5. 前提：小程序须**企业认证**（个人主体无此接口权限），换取按次计费
   （约 0.03 元/次，以微信平台现行规则为准）；隐私协议须含手机号用途。
6. **H5 不支持** `getPhoneNumber`（小程序专有能力），患者 H5 保持原
   短信验证码/身份证后四位绑定流程不变。

### 医护端

- 优先接院内统一认证（企业微信/统一身份平台扫码或 OAuth），openid 仅作设备标识，
  不得仅凭 openid 放行医护权限；角色与可见范围按 RBAC 方案（待院方定义）。
- 未接统一认证前，医护小程序不建议上线；演示口令通道不得带入小程序包体。

### 家属分享

- 患者端 `onShareAppMessage` 分享路径：`/pages/family/index?token={shareToken}`；
  家属打开后凭 shareToken 调 `GET /api/family/{shareToken}`，不要求绑定、不写 openid 关联。
- 分享卡片标题/图片不得含患者姓名、诊断、手术名称等敏感信息（如「手术进度查看」）。
- 撤销/过期后落地页显示失效状态（后端已返回 410 业务码）。

## 4. 订阅消息模板清单（建议，需院方申请审核）

一次性订阅（用户主动授权后发送一条）为主，长期订阅需类目资质，勿默认假设可用。

| 场景 | 触发时机 | 建议字段 | 授权入口 | 后端待建 |
|---|---|---|---|---|
| 排班变更 | 计划时间/手术间变更 | 手术名称（脱敏口径待定）、新时间、手术间 | 首页/手术页「接收变更提醒」 | 变更检测 + 发送记录表 |
| 手术进度 | 入室/开始/结束等节点 | 当前阶段、更新时间、等候提示 | 家属授权创建时、进度页 | 节点事件投影 + 去重 |
| 术前准备 | 术前一日/禁食截止前 | 准备事项、截止时间 | 准备确认区 | 定时任务 + 幂等键 |
| 随访提醒 | 随访任务到期前 | 截止时间、填写入口 | 随访页提交/任务生成时 | 任务到期扫描 |
| 医护待办（可选） | 交接班待确认/急诊 | 类型、数量、时间 | 医护端工作台 | 与 notifications 汇总同源，避免重复推送 |

要求：模板 ID 经 `WECHAT_PATIENT_*`/`WECHAT_STAFF_*` 环境变量注入；发送失败记 `wechat_send_logs`（openid 脱敏、不记 token/secret/data 值），access_token 失效只重试一次不轰炸；
消息内容最小化，不含诊断、住院号；跳转路径落到对应小程序页面并带最小参数。

## 5. 生命周期与自动刷新适配

| 网页现状 | 小程序适配 |
|---|---|
| 进度/等候/家属页 60s 自动刷新 | `onShow` 立即刷新 + 页面可见时定时器；`onHide/onUnload` 清理定时器，后台不轮询 |
| 筛选条件 queryParams 保留 | 页面 data + `wx.setStorageSync` 恢复（排班日期/状态/手术间、质控周期、访视筛选） |
| localStorage 存 token/大字号/未读缓存 | `wx.getStorageSync/setStorageSync`；token 不进分享参数、不打日志 |
| 401 清 token 跳绑定页 | 统一请求封装拦截业务码 401 → 清会话 → `reLaunch` 绑定/登录页；家属页与 `/api/family/**` 除外 |
| H5 底部导航 | 原生 tabBar（患者：首页/手术/消息/我的；医护：工作台/排班/患者/消息/我的），角标 `setTabBarBadge` |
| 大字号开关 | 全局 class + rpx 字号档位，存本地；触控目标 ≥ 88rpx |
| 下拉刷新 | `enablePullDownRefresh` + `onPullDownRefresh` 停动画；失败保留旧数据并提示 |

## 6. 院内网络与域名白名单

- 小程序 request 合法域名须为备案 HTTPS 域名，配置到微信公众平台服务器域名白名单；
  院内系统若仅内网可达，需经院方 DMZ 反向代理/网关暴露 BFF，不得直连 Mongo/ORDB。
- 证书须完整链、TLS 版本满足微信要求；预留域名变更与证书续期责任人。
- 接口基址按环境区分（开发/体验/正式），体验版连测试环境与测试 Mongo，不连生产 ORDB。
- 上传/下载域名本期不需要；如后续加文书附件再单独评估。
- 院内网络策略确认：BFF 出网调微信 `jscode2session`/订阅消息接口的放行（api.weixin.qq.com）。

## 7. 安全要求

- AppSecret 只存服务端环境变量/密钥管理，不进仓库、不进小程序包体、不下发前端。
- `session_key` 不下发；openid/手机号不作为患者身份凭证，绑定仍需住院号 + 身份证后四位校验（手机号验证只替代短信验证码）。手机号全文不落库、不进日志，票据只存哈希与脱敏号。
- token：已有过期（医护默认 12 小时、患者绑定默认 720 小时，环境变量可调）与单会话策略，401 清会话跳绑定/登录页；设备绑定与异常吊销待院方定版。存储用小程序本地存储，不拼 URL。
- 家属 shareToken 出现在分享路径中：保持安全随机、有效期与撤销（已实现），分享标题脱敏；
  评估访问频率限制与家属查看审计（待院方确认）。
- 隐私协议与用户信息授权弹窗按微信审核要求准备；类目与医疗资质材料由院方提供。
- 日志脱敏：不记录 code、session_key、token、shareToken、住院号明文。

## 8. 验收清单

### 需院方/平台账号（阻塞项）

- [ ] 微信公众平台小程序账号（患者端/医护端）、主体与类目资质、隐私协议
- [ ] AppID/AppSecret 交付方式与密钥保管责任人
- [ ] 订阅消息模板申请与审核（§4 清单）
- [ ] 备案 HTTPS 域名、服务器域名白名单、院内网关/DMZ 方案
- [ ] HIS/短信/统一认证接口与负责人（绑定与医护登录）
- [ ] RBAC 角色与可见范围、数据保存期限与审计要求

### 开发验收（账号就绪后）

- [x] 后端 `jscode2session` 换 openid、`wechat_bindings`/bindTicket、订阅发送与 `wechat_send_logs` 已实现（单测 mock HTTP 覆盖）
- [x] 手机号快速验证前后端已接线（getPhoneNumber → 换号 → phoneTicket 核销免短信，单测 mock HTTP 覆盖）；待企业认证主体真机联调授权/拒绝/未开通回退
- [ ] 注入 `WECHAT_PATIENT_ENABLED=true`/`WECHAT_STAFF_ENABLED=true` + 双端密钥与模板 ID 后真机联调登录/绑定/发送
- [ ] 未绑定/已绑定/解绑/换设备四条路径走通，401 拦截不误伤家属页
- [ ] 双端页面映射全覆盖，tabBar 角标与未读/待办数一致
- [ ] 家属分享卡片落地、撤销/过期失效、标题脱敏验证
- [ ] 订阅授权拒绝/同意、发送成功/失败记录、重复触发去重
- [ ] onShow 刷新、后台停轮询、筛选恢复、大字号、弱网失败重试
- [ ] 体验版连测试环境全流程联调（绑定→进度→家属查看→随访→访视→交接班确认）
- [ ] 提审材料：功能截图、测试账号、隐私协议、类目资质


## 9. 患者端原生工程（miniapp/，本轮新增）

工程位置：仓库根目录 `miniapp/`，原生结构（app.js/app.json/app.wxss、
project.config.json、sitemap.json、utils/api.js、utils/format.js、utils/config.js）。
页面（15）：home 首页 / surgeries 我的手术 / progress 手术进度 / messages 消息 /
education 健康宣教 / family 家属脱敏只读（分享路径带 shareToken 参数）/ bind 绑定 / profile 我的 / consult 咨询留言 / prep 术前准备 /
questionnaire 术前问卷 / followup 术后随访 / diary 康复日记 / assistant 智能问答 /
family-manage 家属授权；
tabBar 为首页/手术/消息/我的。对接现有 `/api/patient/*`、`/api/family/{token}`、
`/api/platform/config`，token 存本地存储并以 `X-Token` 头发送，401 清会话跳绑定页
（家属公开接口除外）。订阅消息入口在「我的」页，按 platform/config 判断，
未开通时如实提示「待开通」，不假装可订阅。

### 导入微信开发者工具步骤
1. 打开微信开发者工具 → 导入项目 → 选择仓库 `miniapp/` 目录。
2. AppID：`project.config.json` 已填患者端 AppID（与后端 `WECHAT_PATIENT_APP_ID` 须一致）；
   手机号快速验证另需该小程序为企业认证主体，游客/测试号无法验证此能力。
3. 接口地址：改 `utils/config.js` 的 `baseUrl` 为院方备案 HTTPS 域名（BFF）；
   本地联调可在开发者工具勾选「不校验合法域名、web-view 域名、TLS 版本以及 HTTPS 证书」，
   或在控制台执行 `wx.setStorageSync('api_base_url','http://127.0.0.1:8080')` 覆盖。
4. 编译运行，依次验证绑定 → 首页 → 手术进度 → 消息确认 → 家属分享 → 咨询留言。
5. 体验版：上传代码 → 微信公众平台设为体验版 → 添加体验成员真机扫码。

### 替换 AppID 与域名白名单
- AppID 只改 `project.config.json` 的 `appid`；AppSecret 只存服务端环境变量，
  绝不写进小程序包体或仓库。
- 微信公众平台 → 开发管理 → 开发设置 → 服务器域名：request 合法域名填 BFF 的
  HTTPS 域名（须备案、证书完整链）；本期不需要 uploadFile/downloadFile/socket 域名。
- 院内系统仅内网可达时，经院方 DMZ 反向代理/网关暴露 BFF，不得直连 Mongo/ORDB。
- 订阅消息模板在公众平台申请审核后，模板 ID 经后端
  `WECHAT_PATIENT_SUBSCRIBE_TEMPLATES` 等环境变量注入，前端从 `/api/platform/config?app=patient` 读取。

### 真机预览验收清单（尚未实测）
- [ ] 开发者工具导入无报错，15 个页面均可打开，tabBar 切换与未读角标正常
- [ ] 绑定/解绑/401 跳绑定，家属页免绑定且不被 401 误伤
- [ ] 手机号一键验证：授权成功回填脱敏号+已验证、免短信绑定；拒绝/未开通回退短信表单；票据过期重新验证
- [ ] 首页状态/下一步、进度时间轴、消息已读与确认回执、宣教分阶段
- [ ] 家属分享卡片落地、撤销/过期失效、分享标题脱敏
- [ ] 咨询留言提交与医护回复展示、轮询自动刷新，非急诊提示可见
- [ ] 术前准备确认、术前问卷提交/需补充重提、随访填写、康复日记、智能问答引用来源
- [ ] 订阅消息：未开通提示正确；开通后授权同意/拒绝路径正常
- [ ] onShow 刷新、下拉刷新、弱网失败重试、安全区与小屏排版
- [ ] 真机（iOS/Android 各一台）预览全流程，体验版连测试环境不连生产

明确：本工程仅做 JS 语法与 JSON 合法性静态校验，**未在微信开发者工具编译、
未真机预览、未连后端联调**；微信登录与手机号快速验证前端已接线，订阅消息发送仍待
院方 AppID/AppSecret/模板就绪后联调，手机号验证待企业认证主体真机验证。

## 10. 医护端原生工程（miniapp-staff/，本轮新增）

工程位置：仓库根目录 `miniapp-staff/`，与患者端 `miniapp/` 共用同一套后端
`/api/staff/**`，但为**独立小程序**（正式应独立 AppID；当前 `project.config.json` 为占位 `touristappid`），避免医护功能暴露给患者包体。
原生结构：app.js/app.json/app.wxss、project.config.json、sitemap.json、
utils/api.js（wx.request 封装、token 本地存储 + `X-Token` 头、401 清会话跳登录页）、
utils/format.js、utils/config.js（baseUrl 占位，与患者端共用 BFF 域名）。

页面（12，每页 js/wxml/wxss/json 四件套）：login 医护登录 / dashboard 工作台
（今日概览、待办数、下一台）/ tasks 统一待办（状态与超时筛选、认领/转交/处理、
超时标红）/ schedule 排班（手术间分组、时间轴简化版、重叠标红与间隔提示，
注明计划推算需人工核对、AI 排班冲突解释）/ patients 患者查询 / patient-detail 患者详情
（基本信息与进度节点、资料完整性、术前核查勾选、麻醉及相关文书只读查询、
术前问卷审核、AI 摘要草稿生成/保存/审核并展示来源字段、AI 术前核查清单、AI 访视记录结构化）/ visits 术后访视
（分配、记录、完成/退回）/ handover 交接班（收到的/发出的/全部、新建、
逐项确认、整单确认、AI 交接班草稿）/ consult 咨询回复（非急诊提示、AI 回复草稿）/ quality 质控统计与整改
（7/14/30 天指标分子分母、分母为零不画假率、取消原因分布、整改登记/整改/复核、AI 质控分析）
/ assistant 知识检索与知识库管理（检索引用来源与审核状态、新建条目待审核、
审核通过/退回、种子条目只读）/ profile 我的（退出登录）。
tabBar：工作台 / 排班 / 患者 / 消息（待办）/ 我的，待办数以 pendingCount 显示角标。
视觉统一宿主系统配色（宝蓝 `#1e6fd9` 顶栏、彩色图标块、状态胶囊、白卡柔和阴影，无渐变无薄荷绿），红色只给急诊/超时/高优先级；
rpx 适配、安全区、加载/空/失败重试、onShow 与下拉刷新齐全；字段可选兼容，
缺失显示「未记录」不推断。AI 仅检索与整理草稿（新增 6 项与 H5 同接口、默认模板、可选模型润色），不自动发送/保存，医疗判断由医护负责。

### 导入微信开发者工具步骤
1. 打开微信开发者工具 → 导入项目 → 选择仓库 `miniapp-staff/` 目录。
2. AppID：`project.config.json` 当前为占位 `touristappid`，替换为院方**医护端**
   小程序 AppID（与患者端分开；无 AppID 时可用测试号/游客模式看界面）。
3. 接口地址：改 `utils/config.js` 的 `baseUrl` 为院方备案 HTTPS 域名（BFF，
   与患者端共用）；本地联调可勾选「不校验合法域名」或用本地存储
   `api_base_url` 覆盖连测试环境（不连生产 ORDB）。
4. 编译运行，依次验证登录 → 工作台 → 待办认领/处理 → 排班 → 患者详情核查 →
   访视 → 交接班逐项确认 → 咨询回复 → 质控整改 → 知识检索与审核。
5. 体验版：上传代码 → 微信公众平台设为体验版 → 添加体验成员真机扫码。

### 安全边界（上线前必须）
- 统一认证（企业微信/统一身份平台）接入前沿用现有医护登录；小程序内不保存口令，
  token 存本地存储、不拼 URL、不打日志，401 清会话跳登录页。
- 未接统一认证与 RBAC（岗位可见范围）前，医护小程序不建议正式上线；
  演示口令通道不得带入正式包体。openid 不得作为医护权限凭证。
- AppSecret 只存服务端环境变量，绝不写进小程序包体或仓库；
  request 合法域名在微信公众平台配置 BFF 的备案 HTTPS 域名。
- sitemap 默认不对外索引（医护内部使用）。

### 真机预览验收清单（尚未实测）
- [ ] 开发者工具导入无报错，12 个页面均可打开，tabBar 切换与待办角标正常
- [ ] 登录/退出/401 跳登录，口令不留存
- [ ] 工作台概览与下一台跳转、待办筛选/认领/转交/处理/超时标记
- [ ] 排班日期切换、手术间聚焦、重叠标红与间隔提示
- [ ] 患者查询与详情：完整性、核查勾选回滚、文书缺失状态、问卷审核、摘要审核
- [ ] 访视分配/记录/退回、交接班新建与逐项确认（仅接收人）、咨询回复
- [ ] 质控周期切换与分子分母、整改登记→整改→复核闭环
- [ ] 6 项 AI 草稿入口（核查清单/交接/咨询回复/质控分析/访视结构化/排班解释）生成、编辑、走现有接口保存/发送，不自动落库
- [ ] 知识检索引用、新建条目待审核不对外、审核通过/退回、种子只读
- [ ] onShow 刷新、下拉刷新、弱网失败重试、安全区与小屏排版
- [ ] 真机（iOS/Android 各一台）预览全流程，体验版连测试环境不连生产

明确：本工程仅做 JS 语法与 JSON 合法性静态校验，**未在微信开发者工具编译、
未真机预览、未连后端联调**；统一认证、RBAC、订阅消息仍待院方配置后接入。
