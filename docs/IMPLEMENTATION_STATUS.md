# 实施状态（第一阶段 P0 + 第二阶段家属授权/随访回收）

更新：2026-12-24。需求基线：`docs/围手术期双端移动应用需求文档.md`。
原则：ORDB 只读；所有新增写入只进自有库 `surgery_mobile`。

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

## 上线阻断项（未解决前不得正式上线）

1. **演示通道仍保留**（本轮按要求不删除）：演示短信验证码、医护演示口令。正式环境必须关闭/清空，并接入 HIS 取号 + 真实短信通道、统一身份认证。
2. **RBAC 缺失**：医护端目前仅校验登录，未按岗位（医师/护士/质控）做权限分级；患者详情、文书、质控的可见范围需院方定义后落地。
3. **Token 无过期与吊销策略**：绑定/会话 token 无有效期、无刷新、无设备绑定；需定过期时长、单设备策略与异常吊销。
4. **ORDB 只读账号**：当前连接是否只读取决于部署账号权限，代码层无法保证；上线须使用只读账号并核对字段白名单（状态映射、人员关联规则）。
5. **审计不完整**：已审计：解绑、家属授权创建/撤销、术后访视分配/记录；登录、查看文书、核查确认、待办处理、随访提交、家属查看等关键操作仍需统一审计与保存期限策略。
6. **院方待确认**：临床核查项目与责任角色、宣教/准备内容审核发布流程、质控统计口径（分母与周期）、家属授权范围与有效期、数据保存与隐私要求。
7. **AI 边界**：助手仅功能指南/可选本地模型；正式知识检索、摘要草稿、引用与审核流程未建设，禁止将真实病历发往未经院方批准的模型服务。

## 前端（同轮完成）

- 患者端：底部导航改为首页/手术/消息/我的（共享组件，未读角标），新增手术列表页；首页未读消息置顶、准备阅读确认与本机备忘分离；宣教阶段筛选、消息已读、个人中心（绑定状态/历史入口/解绑确认/大字号）、随访防重复与完整历史、各页加载/空/失败/重试。
- 医护端：底部导航改为工作台/排班/患者/消息/我的（共享组件，新增 `/schedule`）；手术间筛选且筛选条件经 queryParams 保留；下一台可点进详情；文书缺失明确状态；核查确认人/时间可见且失败回滚；待办可标记处理；质控展示周期/来源/分母。

## 验证说明

- 患者端、医护端均已 `npx ng build` 通过。
- 后端已用 JDK 17 `javac --release 15` 对真实 Spring/Mongo/Jackson 依赖编译通过；Maven 中央仓库在本环境经代理 SSL 失败，未能跑完整 `mvn package`。
- 第二阶段后端同样已用上述 javac 方式编译通过。
- 仍需在测试 Mongo 环境执行 `mvn -DskipTests package` 及主流程联调（绑定→消息已读→准备确认→随访去重→医护待办处理→核查→质控；家属授权创建→家属查看→撤销/过期→随访任务→医护访视分配/记录）后方可验收。
