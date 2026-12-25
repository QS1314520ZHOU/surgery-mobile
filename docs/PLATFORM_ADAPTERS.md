# 企业微信 / 钉钉后端适配（医护端）

医护端除微信小程序外，后端已支持嵌入企业微信 / 钉钉工作台：免登换医护会话、
交接班消息推到应用消息 / 工作通知。患者端仍走微信小程序（见
`docs/MINIPROGRAM.md`）。**未连真实企业微信/钉钉联调**，且医护 H5 前端
**尚未接免登跳转**（无企微/钉钉 code 获取与 `/api/platform/wecom|dingtalk/login`
调用代码），参数就绪后仍需前端接线再联调；后端接口填环境变量即可测。

## 1. 接口

| 接口 | 说明 |
|---|---|
| `GET /api/platform/config?app=patient\|staff` | 原微信配置 + `wecom`/`dingtalk` 启用状态（`enabled/configured/corpId/agentId/note`，不含密钥；corpId/agentId 为公开标识，前端免登需要） |
| `POST /api/platform/wecom/login {code}` | 企业微信网页授权 code 换 userid：已绑定返回医护会话 token；未绑定返回 `{needBind:true, bindTicket, expiresInSeconds:600}`；未启用/缺参数 501，不伪造身份 |
| `POST /api/platform/dingtalk/login {code}` | 钉钉免登 code 换 userid，语义同上 |
| 医护 `POST /api/staff/login` 带 `bindTicket` | 口令登录成功后写 `platform_bindings`（先试企业微信/钉钉票据，不属于两平台再试微信票据），响应带 `platformBound/platform` 或 `wechatBound` |
| `POST /api/platform/wechat/phone {code}` | 患者小程序手机号快速验证：`getPhoneNumber` 的 code 经 `wxa/business/getuserphonenumber` 换手机号（复用 `platform.wechat.patient` 配置与 access_token 缓存），返回手机号/脱敏号/一次性 `phoneTicket`；绑定带票据核销后免短信验证码，住院号/身份证后四位仍核对。未启用/缺密钥 501、errcode 502、限流 429。需企业认证主体、按次计费；H5 无此能力走原流程。详见 `docs/MINIPROGRAM.md` §3 |

绑定与日志集合（自有库 `surgery_mobile`）：`platform_bindings`
（platform+externalId+staffId，防串号）、`platform_bind_tickets`
（一次性票据只存 SHA-256 哈希，带 platform 字段）、`platform_send_logs`
（externalId 脱敏，不记 secret/token 全文与消息正文）。唯一索引 `platform_bindings(platform, externalId)`、`platform_bindings(platform, staffId)`
已由后端 `AppIndexInitializer` 启动时自动创建（`surgery.mongo.indexes-enabled=false`
可关、由 DBA 预建）；过期 `platform_bind_tickets` 由定时任务清理（过期后保留 24 小时）。

## 2. 配置（application.yml + 环境变量，密钥不进仓库）

```yaml
platform:
  wecom:
    enabled: ${WECOM_ENABLED:false}
    corp-id: ${WECOM_CORP_ID:}
    agent-id: ${WECOM_AGENT_ID:}
    secret: ${WECOM_SECRET:}
  dingtalk:
    enabled: ${DINGTALK_ENABLED:false}
    corp-id: ${DINGTALK_CORP_ID:}
    app-key: ${DINGTALK_APP_KEY:}
    app-secret: ${DINGTALK_APP_SECRET:}
    agent-id: ${DINGTALK_AGENT_ID:}
  notify-base-url: ${PLATFORM_NOTIFY_BASE_URL:}  # 推送跳转链接前缀，未配发纯文本
```

## 3. 实现方式与版本说明

- 共用基类 `AbstractStaffPlatformService`：配置校验、access_token 缓存
  （过期前 60s 刷新、并发只拉一次、失效 errcode 清缓存重试一次）、
  bindTicket、绑定、发送日志脱敏。`PlatformNotifyService` 为门面：
  `notifyStaff(platform, staffId, title, content, url)` 指定平台推送，
  `notifyStaffAny(...)` 双平台各自判断启用/绑定；未配置/未绑定返回
  `skipped`，失败记日志不影响主流程，绝不伪造发送成功。
- 企业微信：`cgi-bin/gettoken` 取 token，`cgi-bin/auth/getuserinfo`
  用网页授权 code 换 userid（外部联系人只返回 openid，拒绝发医护会话），
  `cgi-bin/message/send` 发应用消息（有链接 textcard、无链接 text）。
  企业微信小程序 `code2session` 是另一条路（需小程序 AppID/Secret），未实现。
- 钉钉：旧版 oapi 体系——`oapi.dingtalk.com/gettoken`（appkey/appsecret）、
  `topapi/v2/user/getuserinfo` 免登换 userid、
  `topapi/message/corpconversation/asyncsend_v2` 工作通知（有链接 OA、
  无链接 text）。新版 `api.dingtalk.com/v1.0/oauth2/accessToken` +
  `x-acs-dingtalk-access-token` 头未混用，后续迁移时三处一起换。
- 已接触发点：交接班创建后推送接收人（`toStaffId` 已绑定任一平台才发，
  内容不含事项正文与患者信息）。待办/咨询等触发可复用 `notifyStaffAny`，
  触发口径待院方确认后挂。

## 4. 院方需提供参数与后台配置步骤

### 企业微信

1. 管理员在企业微信管理后台「应用管理 → 自建」创建应用（如「手术麻醉」），
   可见范围设为相关医护人员。
2. 记录企业 ID（CorpID）、应用 AgentId、应用 Secret，分别填
   `WECOM_CORP_ID / WECOM_AGENT_ID / WECOM_SECRET`，`WECOM_ENABLED=true`。
3. 应用主页填医护 H5 地址（备案 HTTPS 域名）；「网页授权及 JS-SDK」
   可信域名填同一域名（需上传域名校验文件到站点根目录）。
4. 企业可信 IP：后端出口 IP 加入应用「企业可信 IP」，否则取 token/发消息被拒。
5. 工作台入口即该自建应用；医护首次打开走网页授权 code → 未绑定时
   口令登录一次完成绑定，之后免登。

### 钉钉

1. 管理员在钉钉开放平台创建「企业内部应用」，记录 CorpId、AppKey、
   AppSecret、AgentId，填 `DINGTALK_*`，`DINGTALK_ENABLED=true`。
2. 应用首页地址填医护 H5 地址；安全设置里配可信域名（免登与 JSAPI 需要）。
3. 接口权限申请：成员信息读权限、工作通知发送权限；可见范围设为相关医护。
4. 服务器出口 IP 加入应用 IP 白名单（若开启）。
5. 工作台入口即该内部应用；医护首次打开走免登 code → 未绑定时
   口令登录一次完成绑定，之后免登。

### 通用

- Secret/AppSecret 只存服务端环境变量/密钥管理，不进仓库、不进前端包体。
- 患者手机号全文不落库、不进日志：`wechat_phone_tickets` 只存票据哈希与
  脱敏号，绑定记录只记脱敏号与验证方式；过期票据由定时任务清理。
- `PLATFORM_NOTIFY_BASE_URL` 填医护 H5 备案域名，推送卡片可跳转；
  未填只发纯文本。
- 绑定关系是未接统一认证/RBAC 前的过渡方案：平台 userid 不得作为
  医护权限凭证，岗位可见范围仍待 RBAC 落地。

## 5. 联调验收清单（尚未实测）

- [ ] 企业微信：填参数后工作台打开 → 免登 → 首次绑定 → 再次免登直达
- [ ] 企业微信：交接班创建后接收人收到应用消息，卡片跳转正常
- [ ] 钉钉：填参数后工作台打开 → 免登 → 首次绑定 → 再次免登直达
- [ ] 钉钉：交接班创建后接收人收到工作通知，OA 卡片跳转正常
- [ ] 医护 H5 前端免登跳转已接线（企微网页授权/钉钉免登 code 获取 → login 接口 → needBind 时口令绑定）
- [ ] 未绑定/未启用时接口如实返回 needBind/501，不伪造身份
- [ ] 可信域名、可信 IP/白名单、可见范围与权限申请均已配置
- [ ] 发送失败只记 `platform_send_logs`，主流程不受影响
- [ ] 患者手机号快速验证：企业认证主体真机授权换号、免短信绑定、拒绝/未开通回退短信（见 MINIPROGRAM §3）
