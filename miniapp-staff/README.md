# 手术麻醉医护端微信小程序（原生）

医护端原生小程序工程，与患者端 `../miniapp/` 共用同一套后端 `/api/**`，
但为**独立小程序**（独立 AppID），避免医护功能暴露给患者包体。
视觉为宝蓝（#1e6fd9）+ 浅蓝灰底 + 白卡，红色只给急诊、橙色只给超时/异常。

页面（12）：login 登录 / dashboard 工作台 / tasks 统一待办 / schedule 排班 /
patients 患者查询 / patient-detail 患者详情（完整性、核查、文书、问卷审核、
摘要草稿审核）/ visits 术后访视 / handover 交接班 / consult 咨询回复 /
quality 质控与整改 / assistant 知识检索与知识库管理 / profile 我的。
tabBar：工作台 / 排班 / 患者 / 消息（待办）/ 我的，待办数显示角标。

## 快速开始
1. 微信开发者工具导入本目录（`miniapp-staff/`）。
2. `project.config.json` 中 `appid` 替换为院方医护端 AppID（与患者端分开）。
3. `utils/config.js` 中 `baseUrl` 替换为院方备案 HTTPS 域名（BFF 地址，与患者端共用）；
   开发期可勾选「不校验合法域名」或用本地存储 `api_base_url` 覆盖连测试环境。
4. 真机预览前在微信公众平台配置 request 合法域名。

## 安全边界
- 统一认证（企业微信/统一身份平台）接入前沿用现有医护登录；小程序内不保存口令，
  token 存本地存储并以 `X-Token` 头发送，401 清会话跳登录页。
- 未接统一认证与 RBAC 前不建议正式上线（见 `../docs/MINIPROGRAM.md` §3、§10）。
- AI 仅做知识检索与摘要草稿整理，带来源引用、需人工审核，不自动给出医疗判断。

详细步骤、域名白名单与验收清单见 `../docs/MINIPROGRAM.md`。
注意：本工程仅做 JS 语法与 JSON 合法性静态校验，**尚未在微信开发者工具/真机实测**。
