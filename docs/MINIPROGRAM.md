# 微信小程序适配准备（第四阶段）

更新：2026-12-24。本文是**适配准备与验收清单**，不是已打通声明：
当前后端仅提供配置骨架（`GET /api/platform/config`、`POST /api/platform/wechat/login` 占位），
未配置院方小程序 AppID/AppSecret 前，登录接口返回业务码 501，不调用微信接口、不伪造 openid。
既有建设背景见 `docs/手术麻醉双端小程序计划.md`。

## 1. 现状与边界

| 事项 | 状态 |
|---|---|
| 后端业务接口（患者/医护/家属/交接班） | 已有，移动网页与小程序共用同一套 `/api/**` |
| `GET /api/platform/config` | 已实现：返回 `wechatMiniEnabled`（配置开关且密钥齐全才为 true）、`subscribeTemplates`、`note` |
| `POST /api/platform/wechat/login` | 占位：未启用/缺密钥/未接入换取 openid 均返回 501 并说明原因；`code` 为空返回 400 |
| 小程序前端工程 | 患者端原生工程已建 `miniapp/`（touristappid 占位，未在开发者工具/真机实测）；医护端未建 |
| 订阅消息发送 | 未接（需模板审核通过后实现发送与授权记录） |
| 微信支付/医保等 | 不在本项目范围 |

配置项（`server/src/main/resources/application.yml`，密钥仅环境变量注入，禁止写仓库）：

```yaml
app:
  wechat:
    mini-enabled: ${WECHAT_MINI_ENABLED:false}
    app-id: ${WECHAT_MINI_APP_ID:}
    app-secret: ${WECHAT_MINI_APP_SECRET:}
    subscribe-templates: ${WECHAT_SUBSCRIBE_TEMPLATES:}  # 模板 ID 逗号分隔
```

## 2. 页面映射表

建议患者端、医护端为**两个小程序**（主体可同为医院，AppID 分开），避免医护功能暴露给患者包体；
家属只读页放在患者端小程序内，以分享路径进入。tabBar 与现有底部导航保持一致。

### 患者端小程序

| 现有路由（web-patient） | 小程序页面（建议路径） | tabBar | 说明 |
|---|---|---|---|
| `/bind` | `pages/bind/index` | 否 | 绑定住院号；小程序登录后仍需绑定校验（见 §3） |
| `/` 首页 | `pages/home/index` | 是（首页） | 当前阶段/下一步/未读置顶 |
| `/surgeries` | `pages/surgeries/index` | 是（手术） | 手术列表 |
| `/progress/:operId` | `pages/progress/index?operId=` | 否 | 进度时间轴，onShow 刷新 |
| `/consult/:operId` | `pages/consult/index?operId=` | 否 | 术前访视摘要 |
| `/waiting/:operId` | `pages/waiting/index?operId=` | 否 | 家属等候（本人视角） |
| `/messages` | `pages/messages/index` | 是（消息） | 已读/未读，tabBar 角标用未读数 |
| `/settings` | `pages/settings/index` | 是（我的） | 绑定状态/大字号/解绑 |
| `/education` | `pages/education/index` | 否 | 分阶段宣教，从首页快捷入口进 |
| `/survey` | `pages/survey/index` | 否 | 随访任务与问卷 |
| `/assistant` | `pages/assistant/index` | 否 | 知识检索与来源引用 |
| `/family-shares` | `pages/family-shares/index` | 否 | 家属授权管理（创建/撤销） |
| `/family/:token` | `pages/family/index?token=` | 否 | 家属脱敏只读，分享卡片落地页，免绑定 |

### 医护端小程序

| 现有路由（web-staff） | 小程序页面（建议路径） | tabBar | 说明 |
|---|---|---|---|
| `/login` | `pages/login/index` | 否 | 统一认证接入前沿用现有登录；小程序内不得保存口令 |
| `/` 工作台 | `pages/workbench/index` | 是（工作台） | 今日概览/快捷入口/待办数 |
| `/schedule` | `pages/schedule/index` | 是（排班） | 筛选条件存页面 data + 本地缓存恢复 |
| `/patients` | `pages/patients/index` | 是（患者） | 患者查询 |
| `/patients/:operId` | `pages/patient-detail/index?operId=` | 否 | 详情/文书/核查/摘要草稿 |
| `/notifications` | `pages/notifications/index` | 是（消息） | 待办处理，tabBar 角标用 pendingCount |
| `/my-cases` | `pages/my-cases/index` | 是（我的） | 我的台次 |
| `/emergency` | `pages/emergency/index` | 否 | 急诊看板，工作台快捷入口 |
| `/stats` | `pages/stats/index` | 否 | 质控周期指标 |
| `/visits` | `pages/visits/index` | 否 | 术后访视 |
| `/assistant` | `pages/assistant/index` | 否 | 知识检索 |
| （第四阶段新增）交接班 | `pages/handovers/index` | 否 | 我收到的/我发出的/新建/确认，工作台快捷入口 |

## 3. 登录流程（待接入）

### 患者端

1. 小程序启动 `wx.login()` 取一次性 `code`，POST `/api/platform/wechat/login {code}`。
2. 后端以 AppID/AppSecret 调微信 `jscode2session` 换 `openid`（+ `session_key`，仅服务端保存，绝不下发前端）。
3. 后端查自有库 `wechat_bindings`（待建：`openid, visitID, boundAt`）：
   - 已绑定 → 签发与现有患者 token 等价的会话（建议同时落地 token 过期策略，见实施状态阻断项）；
   - 未绑定 → 返回「待绑定」状态，前端进绑定页走现有住院号 + 短信校验，成功后写 `wechat_bindings`。
4. 解绑时同步删除/失效 `wechat_bindings` 并写审计。
5. `code` 一次性、短时效；后端不得记录 `code`/`session_key` 明文日志。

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

要求：模板 ID 经 `WECHAT_SUBSCRIBE_TEMPLATES` 注入；发送失败记录原因不重试轰炸；
消息内容最小化，不含诊断、住院号；跳转路径落到对应小程序页面并带最小参数。

## 5. 生命周期与自动刷新适配

| 网页现状 | 小程序适配 |
|---|---|
| 进度/等候/家属页 60s 自动刷新 | `onShow` 立即刷新 + 页面可见时定时器；`onHide/onUnload` 清理定时器，后台不轮询 |
| 筛选条件 queryParams 保留 | 页面 data + `wx.setStorageSync` 恢复（排班日期/状态/手术间、质控周期、访视筛选） |
| localStorage 存 token/大字号/未读缓存 | `wx.getStorageSync/setStorageSync`；token 不进分享参数、不打日志 |
| 401 清 token 跳绑定页 | 统一请求封装拦截业务码 401 → 清会话 → `reLaunch` 绑定/登录页；家属页与 `/api/family/**` 除外 |
| 悬浮胶囊底部导航 | 原生 tabBar（患者：首页/手术/消息/我的；医护：工作台/排班/患者/消息/我的），角标 `setTabBarBadge` |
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
- `session_key` 不下发；openid 不作为患者身份凭证，绑定仍需住院号 + 短信/统一认证校验。
- token：落地过期与吊销（实施状态阻断项第 3 条）后小程序同步；存储用小程序本地存储，不拼 URL。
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

- [ ] `WECHAT_MINI_ENABLED=true` + 密钥注入后实现 `jscode2session` 换 openid 与 `wechat_bindings`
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
页面：home / surgeries / progress / messages / education / family（家属脱敏只读，
分享路径 `pages/family/index?token=`）/ bind / profile / consult；
tabBar 为首页/手术/消息/我的。对接现有 `/api/patient/*`、`/api/family/{token}`、
`/api/platform/config`，token 存本地存储并以 `X-Token` 头发送，401 清会话跳绑定页
（家属公开接口除外）。订阅消息入口在「我的」页，按 platform/config 判断，
未开通时如实提示「待开通」，不假装可订阅。

### 导入微信开发者工具步骤
1. 打开微信开发者工具 → 导入项目 → 选择仓库 `miniapp/` 目录。
2. AppID：`project.config.json` 中为占位 `touristappid`，替换为院方小程序 AppID
   （无 AppID 时可用测试号/游客模式看界面，但订阅消息、真机分享等能力受限）。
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
  `WECHAT_SUBSCRIBE_TEMPLATES` 环境变量注入，前端从 `/api/platform/config` 读取。

### 真机预览验收清单（尚未实测）
- [ ] 开发者工具导入无报错，9 个页面均可打开，tabBar 切换与未读角标正常
- [ ] 绑定/解绑/401 跳绑定，家属页免绑定且不被 401 误伤
- [ ] 首页状态/下一步、进度时间轴、消息已读与确认回执、宣教分阶段
- [ ] 家属分享卡片落地、撤销/过期失效、分享标题脱敏
- [ ] 咨询留言提交与医护回复展示，非急诊提示可见
- [ ] 订阅消息：未开通提示正确；开通后授权同意/拒绝路径正常
- [ ] onShow 刷新、下拉刷新、弱网失败重试、安全区与小屏排版
- [ ] 真机（iOS/Android 各一台）预览全流程，体验版连测试环境不连生产

明确：本工程仅做 JS 语法与 JSON 合法性静态校验，**未在微信开发者工具编译、
未真机预览、未连后端联调**；微信登录（jscode2session）与订阅消息发送仍待
院方 AppID/AppSecret/模板就绪后接入。
