# 实施状态（四阶段 + 业务闭环扩展 + 双端小程序 + 可选大模型层 + 医护 6 项 AI 草稿）

更新：2026-12-25（各阶段小节为当轮快照，计数/验证以文末最新口径为准）。需求基线：`docs/围手术期双端移动应用需求文档.md`。
原则：ORDB 只读；所有新增写入只进自有库 `surgery_mobile`。
注：各阶段小节中「建议唯一/查询索引」多已由后端自动创建（启动唯一索引 +
定时查询索引自愈，见上线阻断项第 4 条），保留原文作当轮记录。

## 本轮已实现（后端接口）

| 需求 | 接口 | 说明 |
|---|---|---|
| P05 消息中心 | `GET /api/patient/messages`、`POST /api/patient/messages/{id}/read` | 确定性消息 ID（同一状态刷新不变，排班/阶段变化生成新 ID）；含 `type/title/content/time/read/operId/unreadCount`；未排班不生成排班通知；已读写 `patient_message_reads`（visitID+messageId 唯一） |
| P04 分阶段宣教 | `GET /api/patient/education?stage=preop\|day\|postop\|all` | 需患者鉴权；每阶段 ≥2 条；含 `stage/source/updatedAt/reviewed`，来源标注「应用宣教资料（待院方审核）」，不冒充医嘱 |
| P03 准备确认 | `GET /api/patient/surgeries/prep`、`POST /api/patient/surgeries/prep/ack` | prep 增加 `source/updatedAt/contentVersion/acknowledgedAt/staffVerifiedAt`；患者确认写 `prep_acknowledgements`（visitID+operId+contentVersion 唯一、幂等），与医护核查分开记录；6 项核查齐全时推导 `staffVerifiedAt` |
| P06 个人中心 | `GET /api/patient/profile`、`POST /api/patient/unbind` | profile 增加 `bindingStatus/surveyCount/unreadCount`；解绑先校验 token（无效返回 401 业务码），成功写 `audit_logs`（不记录 token 明文） |
| P08 术后随访 | `POST/GET /api/patient/surveys` | 提交校验 operId 属于当前绑定患者；`idempotencyKey` 去重；列表返回完整字段（operId/pain/nausea/activity/sleep/note/createdAt 及旧字段 painScore/mobility/comment/submittedAt）；不再保存 token 明文 |
| S07 消息与待办 | `GET /api/staff/notifications`、`POST /api/staff/notifications/{id}/process` | 确定性 ID；含 `levelLabel/source/status/operId/assignee/processedBy/processedAt/pendingCount`；处理写 `staff_task_processes`（taskId 唯一、幂等）；核查提醒逐台按真实未完成核查生成 |
| S06 核查任务 | `GET/POST /api/staff/patients/{operId}/checks` | item 白名单校验（现有 6 项）；保存 `stage=术前`、`role`、确认人/时间；列表返回完整字段 |
| S01/S09 工作台与质控 | `GET /api/staff/today`、`GET /api/staff/stats` | `next` 增加 `operId`；stats 增加 `meta{period,source,generatedAt}`、`urgentRate`、`documentRate`（均注明分母）,`dailyVolume` 补零近 14 天（Asia/Shanghai）；保留旧字段 |
| P09/S10 助手来源 | `POST /api/app-help` | 响应增加 `sources[{title,version,updatedAt}]`（功能指南来源，待院方审核），保持旧字段兼容 |
| 安全小修 | `GET /api/staff/patients?q=` | 关键词 regex 转义（Pattern.quote），防正则注入/ReDoS |

新增自有库集合：`patient_message_reads`、`prep_acknowledgements`、`staff_task_processes`、`audit_logs`。
建议上线前为其建唯一索引：`patient_message_reads(visitID,messageId)`、`prep_acknowledgements(visitID,operId,contentVersion)`、`staff_task_processes(taskId)`，以及随访 `patient_surveys(visitID,idempotencyKey)`（稀疏）。

## 第二阶段已实现（后端接口，2026-12-24）

| 需求 | 接口 | 说明 |
|---|---|---|
| P07 家属授权 | `POST/GET /api/patient/family-shares`、`POST /api/patient/family-shares/{shareToken}/revoke` | 患者鉴权且校验手术归属；`scope=progress\|progress_waiting`（默认后者），有效期默认 72 小时、限制 1-720；shareToken 为 32 字节安全随机（base64url）；写自有库 `family_shares`，创建/撤销写 `audit_logs`（不记录 shareToken 明文）；撤销仅本人、幂等；列表状态 `active/expired/revoked` |
| P07 家属查看 | `GET /api/family/{shareToken}` | 免患者 token，凭分享 token；不存在 404、已撤销/已过期 410（业务码）；字段白名单脱敏：`patientNameMasked/operId/surgeryName/phaseLabel/roomName/planTime/estimatedEndTime/updatedAt/scope/expiresAt/nodes[{label,time,done}]`，不返回诊断、住院号、身份证、完整姓名、文书；`scope=progress_waiting` 额外返回 `waitingTip`，`scope=progress` 不返回等候提示 |
| P08 随访任务 | `GET /api/patient/surveys/tasks` | 基于当前患者已完成/术后手术生成，`status=pending/submitted`，`dueAt=计划时间+3天` 并在响应 `dueRule` 注明为应用规则 |
| S08 术后访视 | `GET /api/staff/visits?status=all\|pending\|done` | 近 7 天已完成/术后手术（按计划时间、无计划时间按创建时间），合并 `patient_surveys` 与 `staff_visit_records`；含问卷内容、访视状态/责任人/记录/时间；`pendingCount/surveyPendingCount` 为全量口径 |
| S08 分配/记录 | `POST /api/staff/visits/{operId}/assign`、`POST /api/staff/visits/{operId}/record` | 医护鉴权，校验手术存在；分配默认当前医护且状态置 `pending`；记录 `status=done\|pending`、note 上限 1000 字；写自有库 `staff_visit_records`（operId 唯一 upsert），分配/记录写审计（不记录 note 内容） |
| S07 待办汇总 | `GET /api/staff/notifications` | 新增一条术后访视待处理汇总提醒（确定性 ID `staff-visit-pending-{日期}`，`source=术后访视`，operId 指向第一台待访视），避免逐台刷屏 |

第二阶段新增自有库集合：`family_shares`、`staff_visit_records`。建议唯一索引：`family_shares(shareToken)`、`staff_visit_records(operId)`。

### 第二阶段仍待院方确认

- 家属授权范围口径：`progress` 与 `progress_waiting` 的字段边界、是否展示手术名称/手术间、有效期默认值 72 小时与上限 720 小时是否合适、是否需要家属身份核验或访问次数限制。
- 随访时限规则：`dueAt=计划时间+3天` 为应用暂定规则，术后第几天发放/回收、逾期提醒与补填口径待院方确认。
- 访视责任角色：术后访视由麻醉/手术/护理哪方负责、分配规则（按台次人员自动分配还是人工分配）、访视记录是否需写回院方系统，待院方确认；当前仅存自有库。
- 审计完善仍未完成（见上线阻断项第 5 条）：家属查看行为是否记录访问审计、保存期限待定。

## 第三阶段已实现（后端接口，2026-12-24）

| 需求 | 接口 | 说明 |
|---|---|---|
| S09 质控深化 | `GET /api/staff/stats?days=7\|14\|30`（默认 14，兼容旧无参） | 保留旧全量字段；新增 `metrics[{key,label,numerator,denominator,rate,definition}]`：手术量、急诊占比、取消率、麻醉文书完成率、术前核查完成率（自有库 `preop_checks` 已确认项按台次+项去重 / 周期手术量×6）、随访回收率、术后访视完成率（后三者注明应用自有库口径）；比率为百分比，分母为 0 时 `rate=null` 不画假率；`deptVolume` 科室 Top8；`cancelTotal`/`cancelReasons[{reason,count,rate}]` 与 `cancelRate` 同口径：周期内 `schedule.flag=已取消` 为分母，原因依次取质控记录入室后麻醉取消/麻醉开始后手术取消/取消手术的 `text`，无 text 记码名（原因未填写）、无记录记原因未记录，附 `cancelReasonNote`（真库联调后修复双口径，原因落点待院方确认）；`meta` 增加 `days/from/to/timezone/definition`，周期以计划手术时间优先、无计划时间以创建时间兜底，如实注明 |
| P09 知识检索 | `GET /api/patient/knowledge/search?q=`、`GET /api/staff/knowledge/search?q=` | 分别需患者/医护鉴权；种子条目复用分阶段宣教（与 P04 同源）+ 双端功能指南，含 `id/title/body/stage/source/version/updatedAt/reviewed/keywords`，全部标注待院方审核；中文子串+二元组加权匹配，返回 `{list[{id,title,snippet,stage,source,version,updatedAt,reviewed,score}],total,q}`，无结果空列表 |
| P09 助手检索 | `POST /api/app-help` | 先判医疗问题（诊断/用药/麻醉方案等强信号词）→ 明确引导联系医护、不给医疗结论；否则先检索知识条目，命中基于条目正文组织回答，`sources` 返回命中的 `{id,title,version,updatedAt,source}`，`mode=knowledge`；未命中保留原功能指南/可选本地模型逻辑；不接外部模型、不发送真实病历 |
| S10 摘要草稿 | `POST /api/staff/patients/{operId}/summary-draft` | 医护鉴权、校验手术存在；结构化字段（患者/科室/诊断/手术/麻醉/阶段/计划时间/手术间/ASA/禁食/四类文书有无/核查进度/问卷自报）确定性模板拼装，缺失写「未记录」不推断；返回 `{operId,draft,sources[{label,value}],generatedAt,disclaimer}`，disclaimer 明示需医护审核、不构成医疗结论 |
| S10 草稿保存 | `POST /api/staff/patients/{operId}/summary-draft/save`、`GET /api/staff/patients/{operId}/summary-draft` | 保存编辑后草稿至自有库 `staff_summary_drafts`（operId 唯一 upsert，`status=draft`，content 上限 4000 字），写审计（不记录 content）；读取返回 `{content,savedBy,savedAt,status}`，无记录字段为 null |

第三阶段新增自有库集合：`staff_summary_drafts`。建议唯一索引：`staff_summary_drafts(operId)`。

### 第三阶段仍待院方确认

- 知识库审核发布流程：当前为代码内种子（宣教+功能指南，`reviewed=false`）；正式上线需院方审核、版本发布与失效机制，条目维护责任人与更新渠道待定。
- 质控口径：周期以计划时间优先/创建时间兜底、取消以 `schedule.flag=已取消` 判定、取消原因分布已与取消率统一为周期内已取消口径（原因取质控取消相关码 text，实际落点待确认）、核查/随访/访视完成率为应用自有库口径，均待院方质控部门确认后固化；科室维度是否需下钻、是否含取消台次待定。
- 摘要审核责任：草稿由谁审核、审核后是否写回院方系统/病历、保存期限与可见范围待院方确认；当前仅存自有库且状态恒为 `draft`，不自动生成医疗结论。
- AI 边界不变：不接外部模型、不发送真实病历；本地模型（可选）仅做功能问答，正式知识检索扩围与摘要能力评估需院方批准。



## 第四阶段已实现（后端接口，2026-12-24）

| 需求 | 接口 | 说明 |
|---|---|---|
| S11 交接班创建 | `POST /api/staff/handovers` | 医护鉴权；校验接收人非空（≤50 字）、事项 ≥1 且 ≤50 项、每项标题非空（≤200 字）、note/detail ≤1000 字、priority 仅 `normal/high`、`shiftDate` 为 yyyy-MM-dd（默认今天 Asia/Shanghai）；写自有库 `staff_handovers`（`status=pending`），审计 `staff_handover_create`（不记事项正文）；返回 `{id,status,createdAt}` |
| S11 交接班列表 | `GET /api/staff/handovers?box=in\|out\|all`（默认 all） | in=接收人为当前医护、out=发出人为当前医护（姓名匹配）；按 createdAt 倒序上限 50；返回 `{list[{id,fromStaff,toStaff,shiftDate,items,note,status,createdAt,confirmedBy,confirmedAt}],pendingInCount}`，pendingInCount 为待我确认数（全量口径） |
| S11 交接班确认 | `POST /api/staff/handovers/{id}/confirm` | 仅接收人可确认（姓名不匹配返回业务码 403，不存在 404）；幂等（已确认重复调用返回原 confirmedAt，不重复审计）；写 `confirmedBy/confirmedAt/status=confirmed` 并审计 |
| S07 待办汇总 | `GET /api/staff/notifications` | 新增交接班待确认汇总一条（确定性 ID `staff-handover-pending-{最新交接id}`，新交接到达重新提醒；含高优先级事项时 level=high，`source=交接班`，operId 取首个带台次事项） |
| 小程序配置骨架 | `GET /api/platform/config` | 返回 `{wechatMiniEnabled,subscribeTemplates,note}`；开关读配置 `app.wechat.mini-enabled`（环境变量 `WECHAT_MINI_ENABLED`，默认 false），密钥齐全才报 true；模板 ID 经 `WECHAT_SUBSCRIBE_TEMPLATES` 注入 |
| 小程序登录占位 | `POST /api/platform/wechat/login` | 未启用/缺 AppID·AppSecret/未接入换取 openid 均返回业务码 501 并说明原因，code 为空 400；不调用微信接口、不伪造 openid。接入方案见 `docs/MINIPROGRAM.md` |

第四阶段新增自有库集合：`staff_handovers`。建议唯一索引：`staff_handovers(id)`，以及 `(toStaff,status,createdAt)`、`(fromStaff,createdAt)`。
小程序适配文档：`docs/MINIPROGRAM.md`（页面映射、登录流程、订阅消息模板清单、生命周期/刷新、域名白名单、安全、验收清单）。

### 第四阶段仍待院方/平台确认

- 交接班责任口径：接收人当前以姓名匹配（无人员目录/RBAC，同名有串话风险）；正式应按工号/岗位交接，班次定义（白/夜/备班）、未确认超时升级、交接事项是否需关联台次强制校验、保存期限待院方确认。
- 小程序账号与资质：患者/医护小程序 AppID、主体类目、隐私协议、订阅消息模板、备案域名与院内网关，均为上线前阻塞（见 `docs/MINIPROGRAM.md` §8）。
- 院内联调未做：仍需测试 Mongo + HIS/短信/统一认证环境走全流程验收（见验证说明）。

## 业务闭环扩展已实现（后端接口，2026-12-24）

| 需求 | 接口 | 说明 |
|---|---|---|
| 统一待办中心 | `GET /api/staff/notifications`、`POST /api/staff/notifications/{id}/claim`、`POST /api/staff/notifications/{id}/transfer`、`POST /api/staff/notifications/{id}/process` | 每条增加 `claimedBy/claimedAt/transferredFrom/dueAt/dueRule/overdue`；认领状态 `processing`、转交回 `pending` 并记录 `transferredFrom`、处理 `processed`（认领后处理保留 claimedBy，幂等）；状态存自有库 `staff_task_processes` 扩展字段，认领/转交/处理写审计。dueAt 应用规则（待院方确认，`dueRule` 逐条注明）：急诊=生成+2h、核查/资料完整性=手术计划时间、访视=计划+3天、交接=创建+12h、其他=生成+24h；`overdue` 为未处理且已过 dueAt |
| 术前资料完整性 | `GET /api/staff/patients/{operId}/completeness` | 9 项：手术安排、诊断、麻醉方式、ASA、禁食信息、四类文书、术前核查 6 项、患者准备确认、术前问卷提交；返回 `{items[{key,label,status:ok/missing/unknown,detail}],okCount,total,missing[]}`，无麻醉单时 ASA/禁食为 `unknown`，缺失不推断。今日待接手术有缺项时待办增加一条汇总（`source=资料完整性`，批量查询） |
| 术前问卷 | `POST/GET /api/patient/preop-questionnaire`、`GET /api/staff/patients/{operId}/preop-questionnaire`、`POST /api/staff/patients/{operId}/preop-questionnaire/review` | 患者自报（allergy/medication/fasting/smoking/chronic/note 均可选、长度校验、归属校验），写自有库 `preop_questionnaires`（`reviewStatus=pending`）；医护审核 `reviewed/need_more` + comment，写审核人/时间并审计（不记正文）；明确自报+审核，不生成医疗结论 |
| 变更提醒回执 | `GET /api/patient/messages`、`POST /api/patient/messages/{id}/ack` | 排班消息 `needAck=true`，每条含 `ackedAt`；ack 写 `patient_message_acks`（visitID+messageId 唯一、幂等保留首次时间）并同时标已读，审计 `patient_message_ack`；返回 `{ok,ackedAt}` |
| 准备事项闭环 | `POST/GET /api/staff/patients/{operId}/prep-publish`、`GET /api/patient/surgeries/prep` | 医护发布 1-20 项写 `prep_publications`（version 递增，审计不记正文）；医护查看最新发布 + `patientAckAt`；患者 prep 增加 `publishedItems[{title,detail}]/publishedBy/publishedAt/publishedVersion`，无发布为空数组并保留原通用清单 |
| 康复日记 | `POST/GET /api/patient/rehab-diary` | 患者自报 pain（0-10）/activity/note，归属校验，写自有库 `rehab_diary`，列表倒序上限 100 |

业务闭环新增自有库集合：`preop_questionnaires`、`patient_message_acks`、`prep_publications`、`rehab_diary`（`staff_task_processes` 扩展认领/转交字段）。
建议唯一索引：`patient_message_acks(visitID,messageId)`；查询索引：`preop_questionnaires(operId,submittedAt)`、`prep_publications(operId,publishedAt)`、`rehab_diary(visitID,operId,createdAt)`。

### 业务闭环仍待院方确认

- 待办截止/超时升级口径：dueAt 为应用规则（见上），超时后是否升级提醒、转交是否需对方确认、责任人按姓名匹配（同名风险，同交接班）待院方确认；正式应按工号/RBAC。
- 术前问卷字段与审核责任：问卷条目、必填项、审核角色与时限、`need_more` 后患者重填提醒渠道待临床确认；问卷为自报信息，不替代术前访视。
- 资料完整性口径：四类文书是否全部术前必需（如复苏单/镇痛术后才生成）会影响 missing 判定，待院方按阶段定义必需文书集后调整。
- 准备事项发布：发布角色、模板库、与通用清单的优先级、患者确认是否需逐项回执待确认；当前为整单确认。
- 康复日记：记录频次、异常自报（如高疼痛）是否触发医护提醒待临床确认；当前仅记录与查看。

## 剩余清单扩展已实现（后端接口，2026-12-24）

| 需求 | 接口 | 说明 |
|---|---|---|
| 质控整改闭环 | `POST/GET /api/staff/quality-issues`、`POST /api/staff/quality-issues/{id}/rectify`、`POST /api/staff/quality-issues/{id}/review` | 状态机 `open → rectified → closed`，复核 `reopen` 回 `open` 重新整改；仅 `rectified` 可复核、已关闭不可再整改；写自有库 `quality_issues`（title/metricKey/assignee/dueDate/整改与复核人时间），列表含 `openCount` 全量口径，创建/整改/复核写审计（不记正文） |
| 利用率与周转/趋势 | `GET /api/staff/stats?days=` 增加 `roomUtilization`、`trend` | `roomUtilization[{room,count,avgTurnoverMinutes,medianTurnoverMinutes,turnoverSamples,definition}]`：同手术间相邻台次计划时间差为周转间隔样本（计划口径、非实际占用；已取消不计，间隔须在 0-12h，样本<2 时均值/中位数为 null）；`trend[{date,count,urgentRate,documentRate}]` 近 days 每日百分比，分母 0 为 null，归属日期同周期口径 |
| 交接逐项确认+工号 | `POST /api/staff/handovers`（新增 `toStaffId`）、`POST /api/staff/handovers/{id}/items/{index}/confirm`、`GET /api/staff/handovers` | items 增加 `confirmedBy/confirmedAt`（兼容旧数据），逐项确认仅接收人（姓名或工号匹配）、单项幂等，全部确认后整单自动 `confirmed`；原整单 confirm 视为全部确认并补逐项记录；列表含 `toStaffId/itemCount/confirmedItemCount`，收件箱与待确认提醒均按姓名或工号匹配 |
| 咨询留言 | `POST/GET /api/patient/consult-messages`、`GET /api/staff/consult-messages`、`POST /api/staff/consult-messages/{id}/reply` | 患者留言（content 必填，operId 可选且须属于本人）写自有库 `consult_messages`（`status=pending`，存脱敏姓名）；医护列表脱敏展示 + `pendingCount`，回复置 `replied`；响应含 `disclaimer` 明确非急诊通道；待回复汇总一条进医护待办（`source=咨询留言`，新留言重新提醒） |
| 随访批量分配 | `POST /api/staff/visits/batch-assign` | `operIds` 1-100 台逐台 upsert `staff_visit_records`（状态 `pending`），手术不存在/重复计入 `skipped` 不中断整批，返回 `{assigned,skipped,assignee}`，写审计 |
| 摘要审核流 | `POST /api/staff/patients/{operId}/summary-draft/review`、`GET .../summary-draft` | 审核 `approved/returned` + comment，写 `reviewStatus/reviewedBy/reviewedAt/reviewComment` 并审计（不记正文）；草稿未保存拒绝审核；重新保存草稿清空审核状态；GET 返回审核字段与 disclaimer |

剩余清单新增自有库集合：`quality_issues`、`consult_messages`（`staff_handovers.items` 扩展逐项确认字段、`staff_summary_drafts` 扩展审核字段）。
建议查询索引：`quality_issues(status,createdAt)`、`consult_messages(status,createdAt)`、`consult_messages(visitID,createdAt)`、`staff_handovers(toStaffId,status,createdAt)`。

### 剩余清单仍待院方确认

- 质控整改：问题来源（指标自动触发还是人工登记）、整改责任角色与时限、复核关闭标准待质控部门确认；当前为人工登记闭环。
- 利用率口径：当前为计划时间差推算，非实际占用/周转；正式口径需接实际入室/出室时间并由院方定义。
- 交接班：`toStaffId` 与院方工号体系的对应关系、逐项确认是否需签名待确认。
- 咨询留言：回复责任角色与时限、是否纳入病历/随访记录待确认；明确非急诊通道，紧急情况引导线下联系。
- 摘要审核：审核人是否须与保存人不同（四眼原则）、审核通过后写回位置待确认。

## AI 知识库升级与消息实时联动已实现（后端接口，2026-12-24）

| 需求 | 接口 | 说明 |
|---|---|---|
| 知识库管理 | `GET/POST /api/staff/knowledge/entries`、`POST /api/staff/knowledge/entries/{id}/review` | 自有库 `knowledge_entries{title,body,stage,source,version,keywords,reviewStatus:pending/approved/returned,createdBy,createdAt,reviewedBy,reviewedAt,updatedAt}`；新建为 pending，审核 approved/returned 并审计（不记正文）；列表合并种子条目只读展示（`builtin:true`，种子 reviewStatus=pending 待院方审核，status=all/pending 时含种子），含 pending/approved/returned/builtin 计数 |
| 检索与 app-help 引用 | `GET /api/patient/knowledge/search`、`GET /api/staff/knowledge/search`、`POST /api/app-help` | 患者检索/app-help 仅合并种子+已审核（approved）自定义条目，pending/returned 不参与；医护检索含未审核并标注；命中与 sources 均含 `reviewStatus/builtin`；已审核条目回答注明「院内知识库已审核资料」，种子仍注明待院方审核；宣教列表同步合并已审核的术前/当天/术后自定义条目 |
| 摘要来源定位 | `POST /api/staff/patients/{operId}/summary-draft` | sources 每项增加 `locator`（basic/documents/anesthesia/documents/checks/survey/progress/schedule）与可跳转锚点提示 `target`（如 `#documents/#checks/#survey`），保留 label/value |
| 实时事件轮询 | `GET /api/patient/events?since=<epochMillis>`、`GET /api/staff/events?since=` | 轮询方案（WebSocket/SSE 待院内网关确认，事件结构兼容升级）；since 缺失默认近 24h、窗口最长 7 天、上限 50 条倒序；返回 `{serverTime(epochMillis),serverTimeIso,since,events[{type,title,time,operId?,refId}],total,pollNote}`，患者端另含 `unreadCount`、医护端另含 `pendingCount`（与待办中心同口径）。患者事件：留言回复/准备发布/问卷审核/未读消息/确认回执；医护事件：新咨询/交接收到与确认/质控指派整改复核/待办认领转交处理（与本人相关）。基于自有库时间戳聚合，只读 ORDB 校验归属 |

新增自有库集合：`knowledge_entries`。建议查询索引：`knowledge_entries(reviewStatus,updatedAt)`、`consult_messages(visitID,repliedAt)`、`prep_publications(operId,publishedAt)`、`preop_questionnaires(visitID,reviewedAt)`、`staff_task_processes(assignee,updatedAt)`。

### 本轮仍待院方确认

- 知识库审核责任：谁可创建/审核（当前任意已登录医护，RBAC 未落地）、审核是否须双人、种子条目院方审核后如何转正、条目版本与失效机制待确认。
- 实时联动：轮询间隔与院内网关长连接（WebSocket/SSE）方案、事件保留与已读游标是否落库待确认；当前为无状态时间戳轮询，重复拉取靠前端按 refId+time 去重。

## 微信登录与订阅消息后端已实现（2026-12-24）

| 需求 | 接口/触发 | 说明 |
|---|---|---|
| 双端配置 | `application.yml` `platform.wechat.patient/staff` | enabled/app-id/app-secret/subscribe-templates/template-* 全部环境变量（`WECHAT_PATIENT_*`/`WECHAT_STAFF_*`），旧 `WECHAT_MINI_*` 作为患者端回退兼容；密钥不进仓库 |
| 平台配置 | `GET /api/platform/config?app=patient\|staff` | 按端返回 `{app,wechatMiniEnabled,enabled,configured,subscribeTemplates,note}`，不返回 AppSecret/AppID |
| 微信登录 | `POST /api/platform/wechat/login {code,app}` | `jscode2session` 换 openid（超时/errcode 处理，errcode 返回 502）；查 `wechat_bindings`，已绑定复用患者 `bindings`/医护 `staff_sessions` 发 token，未绑定返回 `{needBind:true,bindTicket,expiresInSeconds:600}`；未启用/缺密钥 501 不伪造 openid；session_key 不下发不落库不写日志 |
| 绑定完成 | `POST /api/patient/bind`、`POST /api/staff/login` 带 `bindTicket` | 一次性票据服务端只存 SHA-256 哈希、10 分钟过期、已用/过期/跨端拒绝；写 `wechat_bindings{app,openid,visitID/staffId,status,boundAt}`，同 openid/主体旧绑定失效防串号；响应带 `wechatBound/wechatBindError`。医护绑定为未接统一认证前过渡方案 |
| 手机号快速验证 | `POST /api/platform/wechat/phone {code}` + 绑定带 `phoneTicket` | 患者小程序 `getPhoneNumber` code 经 `getuserphonenumber` 换手机号（patient 配置/access_token 缓存，失效重试一次）；返回手机号/脱敏号/一次性票据，服务端只存哈希与脱敏号、全文不落库不进日志；核销后免短信验证码，住院号/姓名/身份证后四位仍核对（有身份证号强制后四位，无身份证存量可用已验证手机号兜底，未与 ORDB 联系电话比对）；绑定失败退回票据可重试。未启用/缺密钥 501、errcode 502、限流 429（单来源 30/10 分钟、全局 600/10 分钟）。需企业认证主体、按次计费；H5 不支持，保持短信/身份证后四位流程。前端绑定页已接线，未真机联调 |
| 解绑同步 | `POST /api/patient/unbind` | 同步删除患者 `wechat_bindings` 并审计 |
| 订阅发送 | `WechatService.sendSubscribe` + 留言回复触发 | access_token 缓存（过期前 60s 刷新、同端并发只拉一次、失效重试一次）；发送结果写 `wechat_send_logs`（openid 脱敏，不记 secret/token 全文与 data 值）；未配置抛 501，微信 errcode 返回 sent=false 不伪造成功 |
| 触发点 | 留言回复已接入；排班变更/随访提醒为服务方法 | 配置齐全且患者已绑定微信才发，失败只记日志不影响主流程；模板字段映射集中 `WechatTemplates`，需按院方实际模板核对字段名后调整，排班/随访触发时机待模板与口径确认 |

新增自有库集合：`wechat_bindings`、`wechat_bind_tickets`、`wechat_phone_tickets`、`wechat_send_logs`。
建议唯一索引：`wechat_bindings(app,openid)`、`wechat_bindings(app,visitID)`/`(app,staffId)`（稀疏）；
查询索引：`wechat_send_logs(app,createdAt)`；`wechat_bind_tickets`/`wechat_phone_tickets` 过期票据定期清理。

### 本轮仍待院方/平台确认

- 双端 AppID/AppSecret、订阅模板 ID 与模板字段、备案域名白名单、BFF 出网放行（api.weixin.qq.com）就绪后真机联调登录/绑定/发送；手机号快速验证另需患者小程序企业认证与隐私协议手机号用途，真机验授权/拒绝/未开通回退。
- 医护微信绑定与统一认证/RBAC 的关系：未接统一认证前医护小程序不建议正式上线。
- 订阅授权记录与去重策略、排班变更/随访提醒触发时点待确认。

## 企业微信 / 钉钉后端适配已实现（2026-12-24）

医护端工作台免登与消息推送，配置驱动，未连真实平台联调。详见 `docs/PLATFORM_ADAPTERS.md`。

| 需求 | 接口/触发 | 说明 |
|---|---|---|
| 双平台配置 | `application.yml` `platform.wecom` / `platform.dingtalk` / `platform.notify-base-url` | enabled/corp-id/agent-id/secret、enabled/corp-id/app-key/app-secret/agent-id 全部环境变量（`WECOM_*`/`DINGTALK_*`/`PLATFORM_NOTIFY_BASE_URL`）；密钥不进仓库 |
| 平台状态 | `GET /api/platform/config` 附加 `wecom`/`dingtalk` | 返回 `{enabled,configured,corpId,agentId,note}`，不含密钥（corpId/agentId 为公开标识，前端免登需要） |
| 企业微信免登 | `POST /api/platform/wecom/login {code}` | 网页授权 code 经 `auth/getuserinfo` 换 userid（外部联系人只返回 openid，拒绝发医护会话）；已绑定发医护会话，未绑定返回 bindTicket；未启用/缺参数 501 不伪造身份。小程序 code2session 未实现 |
| 钉钉免登 | `POST /api/platform/dingtalk/login {code}` | 旧版 oapi：`gettoken` + `topapi/v2/user/getuserinfo` 换 userid，语义同上；新版 oauth2/accessToken 未混用 |
| 绑定完成 | 医护 `POST /api/staff/login` 带 `bindTicket` | 先试企业微信/钉钉票据（`platform_bind_tickets`，只存哈希、带 platform 字段），不属于两平台再试微信票据；写 `platform_bindings{platform,externalId,staffId,status,boundAt}` 防串号，响应带 `platformBound/platform`。未接统一认证前过渡方案 |
| 消息推送 | `PlatformNotifyService.notifyStaff/notifyStaffAny` + 交接班创建触发 | 企业微信应用消息（textcard/text）、钉钉工作通知（OA/text）；access_token 缓存与失效重试；配置齐全且接收人已绑定任一平台才发，未配置/未绑定 skipped，失败记 `platform_send_logs`（脱敏）不影响主流程；推送不含事项正文与患者信息 |

新增自有库集合：`platform_bindings`、`platform_bind_tickets`、`platform_send_logs`。
建议唯一索引：`platform_bindings(platform,externalId)`、`platform_bindings(platform,staffId)`；
查询索引：`platform_send_logs(platform,createdAt)`；`platform_bind_tickets` 过期票据定期清理。

### 本轮仍待院方/平台确认

- 企业微信 CorpID/AgentId/Secret、可信域名、企业可信 IP、可见范围；钉钉 CorpId/AppKey/AppSecret/AgentId、可信域名、接口权限、IP 白名单就绪后工作台真机联调免登/绑定/推送。
- 待办/咨询等推送触发口径、推送跳转路径（`PLATFORM_NOTIFY_BASE_URL`）待确认；平台 userid 与统一认证/RBAC 的关系待落地。


## 上线阻断项（未解决前不得正式上线）

1. **演示通道默认关闭**：演示短信验证码（`SURGERY_DEMO_SMS_ENABLED=true` 且设置 `SURGERY_MOCK_SMS_CODE` 才生效）、医护演示口令（`SURGERY_STAFF_DEMO_ENABLED=true` 且设置 `SURGERY_STAFF_DEMO_PASSWORD` 才生效），值只走环境变量。正式环境必须保持关闭；短信验证码可插拔适配层已实现（`SMS_PROVIDER=aliyun|tencent|hospital|none`，阿里云/腾讯云/院内 HTTP 三家，验证码只存哈希、限流/过期/校验自有库统一，见 `docs/PLATFORM_ADAPTERS.md` §6），待选定通道填参数真号联调；HIS 取号、统一身份认证仍待接入。无真实短信时患者绑定依赖身份证后四位校验（ORDB 无身份证号的存量记录兜底口径待院方确认）。
2. **RBAC 缺失**：医护端目前仅校验登录，未按岗位（医师/护士/质控）做权限分级；患者详情、文书、质控的可见范围需院方定义后落地。
3. **Token 已有过期与单会话，吊销/设备策略待定**：医护会话默认 12 小时（`SURGERY_STAFF_SESSION_TTL_HOURS`）、患者绑定默认 720 小时（`SURGERY_PATIENT_SESSION_TTL_HOURS`），过期须重新登录/绑定；同一住院号/医护同时只有一个有效 token（后到者胜，唯一索引收敛）。无刷新、无设备绑定，异常吊销与单设备策略仍需院方定版。
4. **ORDB 只读账号**：代码层已有只读拦截（`ReadOnlyMongoTemplate` 拦截 ORDB/DataCenter 写操作）且支持 `MONGO_ORDB_URI`（只读）与 `MONGO_APP_URI`（自有库读写）分离连接、未配时回退 `MONGO_URI`；但代码拦截不替代账号权限，上线仍须使用院方只读账号并核对字段白名单（状态映射、人员关联规则）。自有库唯一索引由 `AppIndexInitializer` 启动时自动创建（`surgery.mongo.indexes-enabled=false` 可关、由 DBA 预建；存量重复数据会使单个索引创建失败并告警，须先去重），查询索引由定时任务每日自愈，过期绑定票据由定时任务清理（过期后保留 24 小时）。
5. **审计仍不完整**：已审计（含 `audit_logs`，不记正文/token 明文）：解绑、家属授权创建/撤销、访视分配/批量分配/记录、摘要草稿保存/审核、交接班创建/整单与逐项确认、待办认领/转交/处理、准备发布、问卷提交/审核、康复日记、消息确认回执、质控整改/复核、咨询留言/回复/转人工/办结、知识条目创建/审核、微信/企微/钉钉绑定与免登。登录成功/失败、查看文书、核查确认、随访提交、家属查看等仍需统一审计与保存期限策略。
6. **院方待确认**：临床核查项目与责任角色、宣教/准备内容审核发布流程、质控统计口径（分母与周期）、家属授权范围与有效期、数据保存与隐私要求。
7. **AI 边界**：知识检索与摘要草稿已按确定性模板落地（见第三阶段），但知识条目未院方审核、摘要审核责任未定；禁止将真实病历发往未经院方批准的模型服务，扩围需院方批准。

## 前端（同轮完成）

- 患者端 H5（16 条路由含家属页）与原生小程序（15 页）：底部导航/tabBar 首页/手术/消息/我的（未读角标）；首页下一步/未读置顶、准备确认与本机备忘分离、宣教阶段筛选、消息已读与确认回执、家属授权/脱敏页、术前问卷、随访防重复与完整历史、康复日记、咨询留言、智能问答、大字号（H5 与小程序均有）、各页加载/空/失败/重试。小程序无独立家属等候页与术前访视摘要页（H5 有 `/waiting/:operId`、`/consult/:operId`），由进度/家属页覆盖。
- 医护端 H5（13 条路由）与原生小程序（12 页）：底部导航/tabBar 工作台/排班/患者/消息/我的；工作台/急诊/我的病例、排班手术间分组与重叠间隔提示、患者详情（完整性/核查/四类文书/问卷审核/准备发布/摘要草稿审核）、统一待办认领转交处理、访视批量分配、交接逐项确认、咨询回复与转人工、质控周期指标与整改、知识检索/新建/审核。新增 6 项 AI 草稿在 H5 与医护小程序均已接页面入口（患者详情：术前核查清单+访视结构化；交接页：交接草稿；咨询页：回复草稿；质控页：质控分析；排班页：冲突解释），均可编辑后走现有接口保存/发送，不自动落库。
- 四端视觉已统一宿主系统配色（宝蓝 `#1e6fd9` 顶栏、彩色图标块、状态胶囊、进度时间线、白卡柔和阴影，无渐变无薄荷绿）。

## 验证说明

- 患者端、医护端 H5 均已 `npx ng build` 通过（历史轮次记录）。
- 后端历轮已用 `javac --release 15` 对真实 Spring/Mongo/Jackson 依赖编译通过；Maven 中央仓库在本环境经代理 SSL 失败，未能跑完整 `mvn package`，待本地 `mvn test` / `mvn -DskipTests package` 复跑确认。
- 双端小程序仅做 JS 语法与 JSON 合法性静态校验，未在微信开发者工具编译、未真机预览（见 `docs/MINIPROGRAM.md`）。

## 自动化测试（后端单元测试）

- 位置：`server/src/test/java/com/hospital/surgerymobile/service/`，JUnit 5 + Mockito（由 `spring-boot-starter-test` 提供），纯单元测试：mock `MongoTemplate` 与协作 Service，不启动 Spring 上下文、不连真实 Mongo。
- 历史快照（当轮 127 个用例，后续轮次已扩至文末最新计数）：`KnowledgeServiceTest`（检索排序/无结果/空查询/来源版本/医疗问题判定/引用/宣教条目）、`StaffHandoverServiceTest`（交接班参数校验、确认 404/403/幂等/成功）、`PatientExtrasServiceFamilyTest`（家属授权 active/expired/revoked 状态、脱敏字段白名单、scope 边界、创建校验与归属）、`StaffServiceStatsTest`（质控分母为 0 时 rate=null、每日量补零、旧比率口径、days 校验）、`PatientFlowServiceMessagesTest`（消息确定性 ID、阶段变更换 ID、未排班无排班通知、取消/急诊/术后消息、已读合并与未读计数）、`BusinessLoopServiceTest`（术前问卷校验/归属/审核、康复日记 pain 校验、准备发布校验与 version 递增）、`BusinessLoopTasksTest`（dueAt 规则、认领/转交/处理状态机、完整性 ok/missing/unknown 与分母、消息 ack 幂等与 needAck 合并）、`QualityConsultServiceTest`（质控整改状态机/校验/404、咨询留言校验/归属/脱敏/回复）、`RemainingListTest`（周转间隔均值中位数与样本不足、每日趋势分母为零、交接逐项确认/工号匹配/幂等、批量分配 skipped、摘要审核流）、`KnowledgeAdminEventsTest`（知识条目创建校验/列表合并种子/审核状态机/患者检索排除 pending 与医护检索标注/已审核引用、事件 since 解析与上限、双端事件聚合）、`WechatServiceTest`（未启用/缺密钥 501、config 不泄密、jscode errcode、bindTicket 绑定/已用/过期、已绑定发会话、access_token 缓存与提前刷新、发送成功/失败日志脱敏、token 失效重试、未配置发送 501、留言回复触发跳过/发送、解绑删除）、`PlatformAdaptersTest`（企业微信/钉钉未启用/缺参数 501、config 不泄密、换码 errcode、外部用户拒绝、bindTicket 绑定/已用/过期/跨平台、已绑定发会话、token 缓存与提前刷新、推送跳过/成功日志脱敏/token 失效重试/业务错误不抛、门面分发）。
- 正常环境运行：`cd server && mvn test`。
- 本环境 Maven 中央仓库经代理 SSL 失败，改用等价方式实际运行并通过（127/127）：curl 下载 junit-platform-console-standalone 1.9.3、mockito-core 4.5.1、byte-buddy、objenesis 到本地 jars 目录（已有 spring/mongo/jackson），`javac -encoding UTF-8 --release 15 -cp 'jars/*'` 编译 main+test 后，用 junit-platform-console-standalone 以显式 jar 列表为 classpath 扫描运行（控制台不展开 classpath 通配符，需逐个列出 jar）。
- 未覆盖：需真实 Mongo 的集成路径（绑定/随访落库、待办处理、访视/摘要保存、质控周期聚合的真实字段口径、交接班并发确认），后续在测试库或 Testcontainers 环境补集成测试，并与主流程联调一并验收。
- 仍需在测试 Mongo 环境执行 `mvn -DskipTests package` 及主流程联调（绑定→消息已读→准备确认→随访去重→医护待办处理→核查→质控；家属授权创建→家属查看→撤销/过期→随访任务→医护访视分配/记录→质控周期指标→知识检索→摘要草稿生成/保存→交接班创建/确认/待办提醒）后方可验收。

## 双端小程序功能覆盖表（2026-12-25 复核，以实际代码为准）

状态：已实现 / 部分实现 / 仅接口 / 仅页面 / 待平台联调。

| 功能 | H5 | 原生小程序 | 后端 | 状态 |
|---|---|---|---|---|
| 患者绑定/解绑 | ✅（短信/身份证后四位，H5 无微信手机号能力） | ✅ 15页内（微信手机号一键验证+短信回退） | ✅ | 已实现（短信三家适配已落地待选通道真号联调/企业认证手机号待联调） |
| 患者首页下一步/进度/消息回执 | ✅ | ✅ | ✅ | 已实现 |
| 家属等候独立页 | ✅ | ⚠️ 进度/家属页覆盖 | ✅ | 部分实现 |
| 术前准备/宣教/问卷/随访/日记 | ✅ | ✅ | ✅ | 已实现（语音朗读仅 H5） |
| 家属授权/撤销/脱敏只读 | ✅ | ✅ | ✅ | 已实现 |
| AI 知识问答+来源审核 | ✅ | ✅ | ✅ | 已实现 |
| 咨询留言+回复轮询 | ✅ | ✅ | ✅ | 已实现 |
| 订阅消息/微信登录/手机号验证 | ❌ 无入口（H5 不支持 getPhoneNumber） | ⚠️ 患者端已接 `wx.login`+手机号一键验证+订阅授权入口；医护端无 `wx.login` 接线 | 发送/换码/换号已实现 | 待平台联调（AppID/模板/企业认证） |
| 大字号设置 | ✅ | ✅ 标准/大字/特大字 | 本地 | 已实现 |
| 医护工作台/急诊/我的病例 | ✅ | ✅ 12页内 | ✅ | 已实现 |
| 待办认领转交处理/实时角标 | ✅ | ✅ | ✅ | 已实现 |
| 排班时间轴/重叠提示 | ✅ | ✅ | ✅ | 已实现 |
| 患者详情/完整性/核查/文书 | ✅ | ✅ | ✅ | 已实现 |
| 问卷审核/准备发布/摘要审核 | ✅ | ✅ | ✅ | 已实现 |
| 访视/批量分配/交接逐项确认 | ✅ | ✅ | ✅ | 已实现 |
| 咨询回复/质控整改/手术间周转 | ✅ | ✅ | ✅ | 已实现 |
| AI 知识检索/新建/审核 | ✅ | ✅ | ✅ | 已实现 |
| 企业微信/钉钉免登推送 | ❌ 前端跳转未做 | ❌ | ✅ | 待平台联调 |
| 医护 6 项 AI 草稿 | ✅ 页面入口齐全 | ✅ 页面入口齐全 | ✅ | 已实现（模板默认、模型可选） |
| 急诊/我的病例 | ✅ `/emergency`、`/my-cases` | ⚠️ 工作台覆盖，无独立页 | ✅ `/api/staff/emergency`、`/api/staff/my-cases` | 部分实现 |

未验证：微信开发者工具编译、真机预览、订阅送达、企微/钉钉真实参数联调。

## A01-A05 / C01-C03 / S11 后端核对（2026-12-24）

| 编号 | 状态 | 说明 |
|---|---|---|
| A01 知识问答 | 已实现 | 知识检索+引用来源/审核状态，医疗问题拦截；可选本地 Ollama，未审核不冒充院方结论 |
| A02 摘要草稿 | 已实现 | 模板草稿+来源定位+保存/审核/退回，缺失写未记录 |
| A03 工作事项汇总 | 本次补齐 | `GET /api/staff/work-summary`：基于待办（含咨询/访视/交接汇总）模板生成当日摘要，含来源条数、时间范围、入口标识、超时/高优先级计数，注明非模型 |
| A04 自然语言统计 | 本次补齐 | `POST /api/staff/stats/query {question}`：固定指标/周期（7/14/30）/科室映射复用质控统计，返回口径与条件；无法识别返回可选指标；不生成/执行任意数据库查询 |
| A05 资料缺项 | 本次补强 | 完整性 items 增加 `applicability`（applicable/unknown/not_applicable）、`locator/target/source` 原始记录定位；汇总增加 `missingItems/unknownItems/notApplicableItems`（`missing` 兼容保留） |
| S11 工作量效率 | 本次补强 | stats 增加 `workload{byDept（全量）,byRoom,byPerson,occupancy,utilizationNote}`；人员维度为自有库应用内操作量（见下节）；占用时长仅进出室成对样本并注明样本量/排除，样本不足不展示；利用率待院方开放时段 |
| C01 消息联动 | 已实现 | RealtimeEventService 轮询、稳定事件标识、去重与游标 |
| C02 微信登录订阅 | 已实现待联调 | 登录换 openid/绑定、手机号快速验证（phoneTicket 核销免短信）、订阅发送与日志；真实 AppID/模板/企业认证待平台联调 |
| C03 企微/钉钉 | 后端已实现 | 免登换 userid/绑定/推送；前端免登跳转属前端范围，真实参数待联调 |

后端测试 134/134 通过（新增 StaffAssistServiceTest 7 个）。

## S04/S06/S08/S11 后端字段缺口补齐（2026-12-24）

| 编号 | 接口契约 | 说明 |
|---|---|---|
| S04 文书来源/更新时间 | 文书接口（结构化与原始）新增 `source/updatedAt/updatedAtField/createdAt` | `source=原手术麻醉系统`（不向用户展示集合名）；`updatedAt` 依次取文书真实字段 `updateTime/updatedAt/lastEditTime/modifyTime/editTime/lastModifiedTime`，无则回退创建时间字段并以 `updatedAtField` 注明实际字段；全缺失为 `null` 不推断；Date/字符串/epoch 统一 ISO；四类文书一致 |
| S06 准备历史版本 | `GET /api/staff/patients/{operId}/prep-publish` 新增 `current/history[{version,publishedBy,publishedAt,items,patientAckStatus:pending\|acknowledged,patientAckAt,unreadCount}]/historyTotal` | `prep_publications` 每次发布一条保留历史（倒序上限 50）；顶层旧字段兼容；患者确认按 `publicationVersion` 记录：`POST /api/patient/surgeries/prep/ack` 可传 `publishedVersion`（未传默认当前最新版，版本不存在报错），`GET prep` 新增 `publishedAckAt/publishedAckStatus`；旧确认无版本字段不归属具体版本 |
| S08 咨询转人工 | `POST /api/staff/consult-messages/{id}/transfer {note?}`、`POST .../resolve {note?}`；列表 `status` 新增 `transferred/resolved`，响应新增 `transferredCount` | 留言新增 `transferStatus:none\|transferred\|resolved/transferNote/transferredBy/transferredAt/transferResolvedBy/transferResolvedAt/transferResolveNote`（旧数据视图默认 `none`）；仅待回复可转、仅已转可办结、重复调用幂等、不存在 404；`pending/pendingCount` 与医护待办排除已办结，待办标题标注含转人工条数；患者事件新增 `consult_transfer`，医护事件新增转人工/办结；审计不记 note 正文 |
| S11 人员工作量 | `GET /api/staff/stats` 的 `workload.byPerson{available,list[{staffName,staffId,visitAssigned,visitCompleted,taskClaimed,taskProcessed,checkConfirmed,handoverConfirmed,consultReplied,prepPublished,total}],note}` | 基于自有库可归属记录按统计周期计数：访视分配/完成、待办认领/处理、核查确认、交接确认、咨询回复、准备发布；口径为应用内操作量、非临床工作量，不推算手术归属；无记录 `available=false,list=[]` 并注明；部分记录仅姓名，同名可能合并 |

后端测试 143/143 通过（新增 BackendFieldGapsTest 9 个；javac --release 15 编译 main+test）。未连 Mongo 运行时联调，文书真实时间字段落点待真库核对。

## 可选大模型层（A01-A04，2026-12-24）

统一封装 `LlmService`（`LlmHttpClient`/`JdkLlmHttpClient`，HTTP 可 mock）。
配置走 `application.yml` 的 `ai:` 段 + 环境变量，默认关闭：

| 配置 | 环境变量 | 默认 |
|---|---|---|
| `ai.enabled` | `AI_ENABLED` | `false` |
| `ai.provider` | `AI_PROVIDER` | `ollama`（或 `openai-compatible`） |
| `ai.base-url` | `AI_BASE_URL` | `http://127.0.0.1:11434` |
| `ai.model` | `AI_MODEL` | `qwen2.5:7b` |
| `ai.api-key` | `AI_API_KEY` | 空（仅环境变量，不写日志） |
| `ai.timeout-seconds` | `AI_TIMEOUT_SECONDS` | `30` |
| `ai.allow-external-endpoint` | `AI_ALLOW_EXTERNAL_ENDPOINT` | `false` |

旧 `surgery.help.ai-enabled` / `surgery.help.model` 仍兼容（本地 Ollama）。

**数据边界**：仅院方批准的本地/内网模型；`base-url` 为公网地址时默认拒绝
启用，确经院方批准才设 `AI_ALLOW_EXTERNAL_ENDPOINT=true`。真实病历不得
发往未经批准的外部模型服务。未配置/调用失败一律回退现有检索、模板与
固定映射，绝不伪造模型结果；不自动医疗决策。

| 编号 | 模型层行为 | 回退 |
|---|---|---|
| A01 知识问答 | 检索到已审核（`approved`）资料且模型可用时，仅基于资料生成，返回 `mode=llm`+`model`+`sources`；医疗问题先拦截、不调用模型；种子条目为待审核不参与生成 | `mode=retrieval` 检索拼接 / `mode=guide` 功能指南 |
| A02 摘要草稿 | 模型润色模板草稿为 `aiDraft`（固定「需医护审核」标注，`aiMode=llm`+`aiModel`），来源定位保留；仅本地/内网配置启用 | `aiDraft=null`、`aiMode=template`，模板 `draft` 不变 |
| A03 工作汇总 | 仅计数/类型（不含姓名、诊断、事项正文）生成 `aiSummary`，`mode=llm`+`model`；原始计数与模板 `summary` 始终返回，模型文案不替代业务数据 | `mode=template`、`aiSummary=null` |
| A04 自然语言统计 | 固定映射未识别时模型解析意图为固定指标/周期/科室 JSON，白名单校验（非法整体丢弃），再走现有统计，返回 `parseMode=llm`；禁止模型生成查询语句 | `parseMode=rule`；未识别返回可选指标 |

后端测试 157/157 通过（新增 `LlmServiceTest` 14 个：未启用不调用、公网端点
默认拦截、Ollama/OpenAI 兼容生成、失败回退、医疗拦截不调用模型、A01 已审核
生成与检索回退、A03 aiSummary 与计数保留、A04 白名单与非法意图丢弃、
A02 润色与回退；javac --release 15 编译 main+test）。未连真实模型/Mongo
运行时联调；前端对 `mode=llm/aiSummary/aiDraft/parseMode` 的展示已接入（医护 H5 助手/患者详情页显示模式与模型名）。

## 医护 AI 草稿扩展已实现（后端接口，2026-12-25）

统一服务 `StaffAiService` + `StaffController` 6 个接口，全部需医护鉴权
（`X-Token`，401/400/404 口径与现有端点一致）。共同口径：**AI 仅整理
草稿、人工确认**——不自动医疗决策、不自动发送、不自动创建交接/回复/
访视记录，保存一律走现有业务接口；草稿不落库、生成即返回，不写 ORDB。
基线为基于真实业务数据的确定性模板；可选大模型层（`ai:` 配置，默认关、
公网端点默认拒绝，见上节）未启用/调用失败/输出校验不通过一律回退模板
全文，返回 `mode=template`；模型成功才 `mode=llm` 并带 `model`。
状态/计数/问题判定始终以规则为准，模型只能润色文案。喂模型只喂必要
脱敏字段：不喂姓名/住院号/身份证/电话；手术名/科室/阶段/计数/状态/
指标数值可喂；咨询正文与访视文本为提交方主动提交的整理对象，喂前先做
手机号/身份证号/座机/长数字串脱敏替换。参数限长：operId ≤64、shift
≤50、留言 id ≤128、访视文本必填 ≤4000、days 仅 7/14/30（默认 14）、
date 为 yyyy-MM-dd（默认今天）。

| 接口 | 数据来源与返回 | 模型喂入与回退 |
|---|---|---|
| `POST /api/staff/ai/preop-checklist {operId}` | 手术详情（不存在 404）+ 完整性 + 术前核查勾选 + 问卷审核状态 + 准备发布/患者确认；返回 `{operId,mode,model?,title,draftText,items[{key,label,detail,status:done\|pending\|unknown,source}],note,generatedAt}`。文书/问卷/准备确认/核查/禁食禁饮逐项按真实状态判定，资料不足写 `unknown` 不伪造已完成 | 只喂手术名/科室/阶段与逐项 label+status；模型 JSON 润色 draftText/items 说明，status 不取模型值，说明与状态矛盾或解析失败回退模板全文 |
| `POST /api/staff/ai/handover-draft {shift?}` | 待办中心 + 咨询待回复数 + 访视待处理数 + 待确认交接数；返回 `{mode,model?,shift,draftText,counts{pending,overdue,highPriority,consult,visits,handover,tasks},note,generatedAt}`。counts 中 pending/overdue/highPriority/tasks 为待办中心条数，consult/visits/handover 为业务待处理数（与待办汇总条目对应、勿重复计数，note 已注明）；模板 draftText 含高优先级/超时与待办明细标题供编辑 | 只喂计数与类型（不含事项标题/患者信息），模型生成概要段、本地明细拼接在其后；失败回退模板全文。不自动创建交接，编辑后走 `POST /api/staff/handovers` |
| `POST /api/staff/consult-messages/{id}/ai-reply-draft` | 按 id 取咨询留言（不存在 404，已回复/已转人工/已办结也可生成并在 `status/transferStatus/note` 标注）；按关键词分类（用药/病情症状/手术安排/费用医保/报告结果/出院康复/其他）；返回 `{messageId,mode,model?,draftText,questionSummary,category,status,transferStatus,note,generatedAt}`，草稿 ≤1000 字与现有回复上限对齐，含【需医护补充】占位 | 只喂分类/状态与脱敏后正文；模型草稿须保留医护补充占位且不得含剂量/用药指令，否则回退模板；涉及病情/用药本地强制追加线下当面评估提示。不自动发送，编辑后走现有 `POST .../reply` |
| `POST /api/staff/ai/quality-analysis {days?}` | `stats` 周期指标 + 取消原因分布 + 手术间周转；返回 `{mode,model?,days,draftText,findings[{label,value,comment}],suggestions[],note,generatedAt}`。模板确定性挑异常：完成率类 <90% 关注（<70% 明显偏低）、取消率 ≥5%、取消原因首位、急诊占比 ≥30%、周转平均 >180 分钟或 <30 分钟；无异常如实说未发现明显异常，分母为 0/无手术记录写资料不足、不视为正常 | 只喂指标数值与取消原因计数，不喂患者信息；findings/suggestions 保持规则结果，模型仅整理 draftText 且须提及关注项（无异常时须明说未发现），否则回退模板。不自动创建质控问题，登记走现有质控接口 |
| `POST /api/staff/ai/visit-structure {operId,text}` | 校验手术存在（404）；模板按关键词抽取疼痛/恶心呕吐/活动/进食/伤口/体温/睡眠/排尿/排气排便/呼吸/意识精神的原文分句（否定表述原样保留），未提及不编造；返回 `{operId,mode,model?,draftText,entries[{label,value}],note,generatedAt}` | 只喂脱敏后访视文本；模型 JSON 条目标签须在白名单且原文确有对应关键词、数值须全部来自原文，解析/校验失败回退模板抽取。不自动保存，确认后走现有访视记录接口（note 上限 1000 字） |
| `POST /api/staff/ai/schedule-explain {date?}` | 当日排班（已取消台次不计入）；返回 `{mode,model?,date,draftText,issues[{type:overlap\|short_gap\|missing_time,roomName,detail}],note,generatedAt}`。仅按计划开始时间判定（无预计时长数据，note 已注明）：同手术间同一计划时间=重叠、间隔 <30 分钟=过短、无计划时间=缺失；未记录手术间台次在草稿中单独提示未做同间检测 | 只喂问题摘要计数与手术间号，模型生成概要段、本地问题明细拼接在其后；失败回退模板全文。不自动改排班 |

新增单测 `StaffAiServiceTest`（20 个用例，mock 协作 Service + 假 `LlmService` 子类，
不连 Mongo/真实模型）：模板回退（llm disabled）、模型不得改核查 status
（矛盾输出回退/合法润色保留规则状态）、脱敏（手机号/身份证/座机/长
数字、prompt 不含标识）、参数校验、咨询草稿不自动发送（未调用 reply）
与剂量守卫、质控异常/无异常/无数据口径、访视抽取与数值守卫、排班
重叠/短间隔/缺失时间检测；另有 `StaffAiControllerTest`（2 个）覆盖
鉴权先于参数校验。前端接线：医护 H5 与医护小程序 6 项均已接页面入口
（见「前端」节），生成结果可编辑，保存/发送走现有业务接口。

**当前测试规模（2026-12-25 静态计数）**：`server/src/test` 共 23 个测试文件、
249 个 `@Test` 用例（含上述 AI 用例及安全/幂等并发/性能/演示开关/时间格式等
后续轮次新增的 `SecurityAuditTest`、`IdempotencyConcurrencyTest`、
`PerformanceAuditTest`、`DemoCodeSwitchTest`、`TimeFormatTest`、
`GlobalExceptionHandlerTest`）。本文各节 127/134/143/157 等为当轮历史快照。
本环境无 Java/Maven，未实际运行全量测试；待本地 `cd server && mvn test`
复跑确认全绿后再更新通过数，不以静态计数冒充通过结果。

**接口清单补记**：本文各表未逐项展开的既有接口包括患者
`GET /api/patient/surgeries/consult`、`GET /api/patient/surgeries/waiting`，
医护 `GET /api/staff/emergency`、`GET /api/staff/my-cases`；全量接口以
`README.md`「API 摘要」与各 Controller 为准。
