# 平台后端适配（企业微信 / 钉钉 / 短信）

医护端除微信小程序外，后端已支持嵌入企业微信 / 钉钉工作台：免登换医护会话、
交接班消息推到应用消息 / 工作通知。患者绑定短信验证码为可插拔适配层
（阿里云 / 腾讯云 / 院内 HTTP，见 §6），不同医院按自有通道选一家配置。
患者端仍走微信小程序（见 `docs/MINIPROGRAM.md`）。
**未连真实企业微信/钉钉/短信平台联调**，且医护 H5 前端
**尚未接免登跳转**（无企微/钉钉 code 获取与 `/api/platform/wecom|dingtalk/login`
调用代码），参数就绪后仍需前端接线再联调；后端接口填环境变量即可测。

## 1. 接口

| 接口 | 说明 |
|---|---|
| `GET /api/platform/config?app=patient\|staff` | 原微信配置 + `wecom`/`dingtalk` 启用状态（`enabled/configured/corpId/agentId/note`，不含密钥；corpId/agentId 为公开标识，前端免登需要） |
| `POST /api/platform/wecom/login {code}` | 企业微信网页授权 code 换 userid：已绑定返回医护会话 token；未绑定返回 `{needBind:true, bindTicket, expiresInSeconds:600}`；未启用/缺参数 501，不伪造身份 |
| `POST /api/platform/dingtalk/login {code}` | 钉钉免登 code 换 userid，语义同上 |
| 医护 `POST /api/staff/login` 带 `bindTicket` | 口令登录成功后写 `platform_bindings`（先试企业微信/钉钉票据，不属于两平台再试微信票据），响应带 `platformBound/platform` 或 `wechatBound` |
| `POST /api/patient/sms/send {visitID,name,idCardLast4,phone}` | 患者绑定短信验证码：`sms.provider=aliyun\|tencent\|hospital` 选通道，先核对住院记录再发送，成功返回 `{maskedPhone,expiresInSeconds,resendAfterSeconds,provider}` 不回验证码；未配置 501、平台失败 502、超限流 429。绑定 `POST /api/patient/bind` 带 `{phone,smsCode}` 校验（见 §6） |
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
- [ ] 短信验证码：选定 provider 真机/真号发送→绑定→错误/过期/限流/平台失败提示（见 §6）

## 6. 短信验证码可插拔适配（患者绑定）

不同医院短信通道不同，后端做成可插拔适配层，一套代码三家可选，
切换只改环境变量不改代码：

| `SMS_PROVIDER` | 适用 | 实现 |
|---|---|---|
| `aliyun` | 阿里云短信 | Dysmsapi `SendSms`（2017-05-25），RPC 签名 HMAC-SHA1 自行签名，不引 SDK；POST 表单，手机号/验证码不进 URL |
| `tencent` | 腾讯云短信 | `SendSms`（2021-01-11），TC3-HMAC-SHA256 自行签名，不引 SDK；手机号 E.164（+86） |
| `hospital` | 院内已有短信平台/网关 | 通用 HTTP POST 模板：URL/请求头/请求体模板/成功判定全配置化 |
| `none`（默认） | 未开通 | 不发送，接口如实 501；本地演示码另走演示开关（真实 provider 优先于演示码） |

### 6.1 统一口径（与 provider 无关）

- 接口：`POST /api/patient/sms/send {visitID,name,idCardLast4,phone}` →
  成功 `{maskedPhone,expiresInSeconds,resendAfterSeconds,provider}`，
  **不回验证码**；绑定 `POST /api/patient/bind` 带 `{phone,smsCode}` 校验。
  双端绑定页（患者小程序/H5）已接手机号输入；微信手机号一键验证仍可替代短信。
- 发送前先核对住院号+姓名+身份证后四位与 ORDB 手术记录一致
  （无身份证号存量记录以住院号+姓名为准），防任意号码被刷短信；
  核对失败 401 且不调用平台、不产生费用。
- 验证码 6 位数字，生成/存储/过期/限流/校验在自有库
  `sms_verification_codes` 统一实现：只存 PBKDF2 哈希（随机盐）+
  手机号 SHA-256 哈希与脱敏号，**验证码与手机号全文不落库、不进日志**；
  默认 5 分钟过期、新码发送成功旧码作废、校验错误计次（默认 5 次作废）、
  绑定成功后原子消费（身份核对失败不消费，改对可重试）。
- 限流（按库内记录计数，多实例共享；发送失败也计数）：
  重发间隔 60 秒、单号 5 次/小时与 10 次/天、单住院号 10 次/天、
  单来源 60 次/小时、全局 1000 次/小时，超限 429 且不调用平台。
  均可经环境变量调整：`SMS_CODE_TTL_MINUTES`、`SMS_RESEND_INTERVAL_SECONDS`、
  `SMS_MAX_VERIFY_ATTEMPTS`、`SMS_MAX_PER_PHONE_PER_HOUR`、
  `SMS_MAX_PER_PHONE_PER_DAY`、`SMS_MAX_PER_VISIT_PER_DAY`、
  `SMS_MAX_PER_CLIENT_PER_HOUR`、`SMS_MAX_GLOBAL_PER_HOUR`、
  `SMS_TIMEOUT_SECONDS`（默认值见 `application.yml` `sms:` 段）。
  阿里云/腾讯云 endpoint 与地域一般不改，特殊接入点才设
  `SMS_ALIYUN_ENDPOINT`/`SMS_ALIYUN_REGION_ID`/`SMS_TENCENT_ENDPOINT`。
- 绑定口径：ORDB 有身份证号时后四位仍强制匹配，短信验证码是附加因子；
  无身份证号存量记录可用已校验短信验证码兜底（与微信手机号同口径，
  未与 ORDB 联系电话比对，字段口径待院方确认）。
  院方要求双因子时设 `SMS_CODE_REQUIRED=true`，绑定不填验证码直接 400
  （微信手机号已验证除外）。默认 `false` 保持现有身份证后四位口径。
- 未配置（选了 provider 但缺必填参数）501 并列出缺失的环境变量名；
  平台拒绝/网络失败 502 并带平台错误码与脱敏后原因，不伪造已发送；
  平台回执号（BizId/SerialNo/院内 msgId）落库对账，记录过期 30 天后清理。
- `GET /api/platform/config` 附 `sms{provider,enabled,configured,
  codeRequired,codeTtlMinutes,resendIntervalSeconds}`，不含密钥/签名/模板值。

### 6.2 阿里云短信开通与配置

1. 阿里云控制台开通短信服务，完成企业实名认证并充值/开通按量付费。
2. 短信服务控制台申请**签名**（如医院名，须与资质一致）与**验证码模板**
   （如「您的验证码为 ${code}，5 分钟内有效，请勿泄露」），审核通过后
   记录签名名称与模板 Code（`SMS_xxxx`）。
3. RAM 访问控制建子账号，仅授权短信发送（`dysms:SendSms`），
   创建 AccessKey；不要用主账号 AccessKey。
4. 后端环境变量（密钥只走环境变量/密钥管理，不进仓库）：

```bash
SMS_PROVIDER=aliyun
SMS_ALIYUN_ACCESS_KEY_ID=<RAM子账号AccessKeyId>
SMS_ALIYUN_ACCESS_KEY_SECRET=<RAM子账号AccessKeySecret>
SMS_ALIYUN_SIGN_NAME=<审核通过的签名>          # 或通用 SMS_SIGN_NAME
SMS_ALIYUN_TEMPLATE_CODE=<审核通过的模板Code>  # 或通用 SMS_TEMPLATE_CODE
# 模板变量名与默认 code 不同时调整；模板含有效期变量时填变量名
SMS_ALIYUN_TEMPLATE_PARAM_CODE=code
SMS_ALIYUN_TEMPLATE_PARAM_MINUTES=             # 如 minutes
```

5. 后端出口 IP 如需加白：在阿里云短信控制台/云防火墙按院方策略放行
   `dysmsapi.aliyuncs.com` 出网。发送记录、回执与失败原因在短信控制台查；
   常见错误 `isv.BUSINESS_LIMIT_CONTROL`（流控）、
   `isv.SMS_SIGNATURE_ILLEGAL`（签名未审核/不匹配）、
   `isv.TEMPLATE_MISSING_PARAMETERS`（模板变量对不上）会原样带回前端提示。

### 6.3 腾讯云短信开通与配置

1. 腾讯云控制台开通短信服务，完成企业实名认证并充值。
2. 短信控制台创建**应用**（记录 SmsSdkAppId），申请**签名**与
   **正文模板**（验证码类，如「{1}为您的验证码，{2}分钟内有效」），
   审核通过后记录签名内容与模板 ID。
3. CAM 访问管理建子账号，仅授权 `sms:SendSms`，创建 SecretId/SecretKey；
   不要用主账号密钥。
4. 后端环境变量：

```bash
SMS_PROVIDER=tencent
SMS_TENCENT_SECRET_ID=<CAM子账号SecretId>
SMS_TENCENT_SECRET_KEY=<CAM子账号SecretKey>
SMS_TENCENT_SDK_APP_ID=<短信应用SdkAppId>
SMS_TENCENT_SIGN_NAME=<审核通过的签名>        # 或通用 SMS_SIGN_NAME
SMS_TENCENT_TEMPLATE_ID=<审核通过的模板ID>   # 或通用 SMS_TEMPLATE_CODE
# 模板参数顺序，个数须与审核模板变量一致：单变量 code；双变量 code,minutes
SMS_TENCENT_TEMPLATE_PARAMS=code
SMS_TENCENT_REGION=ap-guangzhou
```

5. 后端出网放行 `sms.tencentcloudapi.com`。发送记录与回执在短信控制台查；
   `AuthFailure.*` 多为密钥/签名问题，`LimitExceeded.*` 为平台流控，
   错误码会原样带回前端提示。

### 6.4 院内短信平台开通与配置

向信息科/平台厂商拿到接口文档后，按文档填配置（无需改代码）：

```bash
SMS_PROVIDER=hospital
SMS_HOSPITAL_URL=http://<院内短信网关地址>/send
# 请求头 JSON（令牌只走环境变量）；无鉴权头可不填
SMS_HOSPITAL_HEADERS_JSON='{"Authorization":"Bearer <院内令牌>"}'
# 请求体模板，占位符 {{phone}} {{code}} {{signName}} {{templateCode}}
# {{minutes}} {{purpose}}；不填用默认 JSON 体
# {phone,code,signName,templateCode,expireMinutes,purpose}
SMS_HOSPITAL_BODY_TEMPLATE='{"mobile":"{{phone}}","content":"您的验证码为{{code}}，{{minutes}}分钟内有效"}'
SMS_HOSPITAL_CONTENT_TYPE=application/json; charset=utf-8
SMS_HOSPITAL_SIGN_NAME=<院内签名>        # 或通用 SMS_SIGN_NAME
SMS_HOSPITAL_TEMPLATE_CODE=<院内模板号>  # 或通用 SMS_TEMPLATE_CODE
# 成功判定：响应 JSON 路径与期望值（如 {"code":0,...} 填 code / 0；
# {"data":{"status":"SUCCESS"}} 填 data.status / SUCCESS；
# 数组用 data[0].code）。不填只看 HTTP 2xx。
SMS_HOSPITAL_SUCCESS_JSON_PATH=code
SMS_HOSPITAL_SUCCESS_VALUE=0
SMS_HOSPITAL_MESSAGE_JSON_PATH=msg       # 失败原因路径（可选）
SMS_HOSPITAL_MESSAGE_ID_JSON_PATH=data.msgId  # 平台消息ID路径（可选，对账）
```

- 表单接口：`SMS_HOSPITAL_CONTENT_TYPE=application/x-www-form-urlencoded`，
  请求体模板写 `mobile={{phone}}&code={{code}}`，填充值自动 URL 编码；
  JSON 体自动转义。未知占位符报 501 不发送，防模板原文被当短信发出。
- 令牌放请求头不要拼 URL（网关日志会留痕）；内网 http 须在院内网络内，
  跨网段优先 https。
- 覆盖边界：若院内平台要求请求签名算法（HMAC/国密）、XML 响应或
  先取 token 再发送，本通用模板覆盖不了，需按接口文档再加专用 provider，
  不要在配置里硬凑。

### 6.5 联调验收（尚未实测）

- [ ] 选定 provider 填参数后，绑定页填真实手机号收到验证码并绑定成功
- [ ] 错误验证码/过期/重复使用/错误次数超限均被拒且提示明确
- [ ] 60 秒内重发、单号超限被 429 拦下且平台无新增发送记录
- [ ] 住院号/姓名/身份证后四位不匹配时不发送（平台无记录）
- [ ] 平台侧停用签名/模板或填错密钥时接口如实 502，不伪造已发送
- [ ] `SMS_PROVIDER=none` 时接口 501；演示码仅本地演示开关开启时可用
- [ ] 发送记录在平台控制台可对账（BizId/SerialNo/院内 msgId 与自有库一致）
