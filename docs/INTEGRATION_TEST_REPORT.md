# 真库联调对账与流程验证报告

日期：2026-12-24  
环境：本地 MongoDB ORDB（演示库）+ `surgery-mobile` 后端  
单测：`mvn test` 通过（5 个新增测试类）

## 1. 测试数据

已写入带「联调」前缀的覆盖数据（脚本 `server/seed_test_data.js`）：

| operId | 患者 | 状态 | 用途 |
|---|---|---|---|
| a1…001 | 联调患者甲 | scheduled / 已安排 | 今日排班、术前核查 |
| a1…002 | 联调患者乙 | inRoom + urgent | 急诊看板、进行中 |
| a1…003 | 联调患者丙 | shuHou | 随访任务、家属分享 |
| a1…004 | 联调患者丁 | 已取消 | 取消率 |
| a1…005 | 联调患者戊 | shuHou + 麻醉单 | 文书完成率、访视 |

应用库同步种子：`preop_checks`×3、`patient_surveys`×1、`staff_visit_records`×1。

清理：`db.operation.deleteMany({'patient.name':/^联调/})` 及应用库对应 operId。

## 2. 流程验证结果（API）

| 流程 | 结果 | 说明 |
|---|---|---|
| 医护登录（手麻 MD5） | 通过 | 黄勇智 / 123456 |
| 病人绑定 | 通过 | TEST000003 / 联调患者丙 |
| 今日排班 today | 通过 | total=4 done=1 inProgress=1 urgent=1 |
| 急诊看板 | 通过 | 联调患者乙 |
| 访视列表 | 通过 | 字段为 **patientName**（非 name） |
| 访视分配→完成 | 通过 | `POST /api/staff/visits/{operId}/assign\|record` |
| 交接班创建→确认 | 通过 | 仅接收人可确认；自交接（to=from）允许 |
| 通知生成与 process | 通过 | 急诊/未完成/核查/访视 待办；process 返回 processed |
| 术前核查读写 | 通过 | 4/6 项已勾选，含 stage/role |
| 病人问卷提交 | 通过 | tasks 显示 submitted，dueAt=计划时间+3天 |
| 家属分享 | 通过 | shareToken + scope |
| 知识检索 | 通过 | 禁食命中术前禁食条目 |
| 进度/术前/访视摘要/等候 | 通过 | 病人端四接口 code=0 |

## 3. 统计口径对账（days=7 / 14 / 30）

| 指标 | API | Mongo 直查（联调窗） | 结论 |
|---|---|---|---|
| periodOperationTotal d7 | 5 | 联调 5 台 planTime∈近7天 | 一致 |
| periodOperationTotal d14 | 5 | 同上 | 一致 |
| periodOperationTotal d30 | 33 | 真实 28 + 联调 5 | 一致 |
| urgentRate | 1/5=20% | 乙 urgent | 一致 |
| cancelRate | 1/5=20% | 丁 schedule.flag=已取消 | 一致 |
| documentRate | 1/5=20% | 仅戊有 mazuiDan | 一致 |
| surveyRecoveryRate | 1/2=50% | 丙已提交 | 一致 |
| visitCompletionRate | 1/2=50% | 戊访视 done | 一致 |
| todaySchedule | 4 | 今日 4 台联调 | 一致 |

### 已确认的口径问题

1. **取消双口径**  
   - `cancelRate` 分子：`schedule.flag=已取消`（可靠，1021 条历史 + 联调 1）  
   - `cancelTotal` / `cancelReasons`：`zhiKongItemData.zkItemcode='取消手术'` → **库内 0 条**  
   - 真实相关码为 `入室后麻醉取消`、`麻醉开始后手术取消`，且 `text` 几乎全空，`comReasons` 只在 config  
   - **建议**：原因分布改读 `zhiKongItemConfig` 的模板原因 + 用 schedule 取消作分子；或院方确认取消原因实际落在哪个字段
   - **修复（2026-12-24）**：`cancelTotal`/`cancelReasons` 已与 `cancelRate` 统一为周期内 `schedule.flag=已取消` 口径；原因依次取入室后麻醉取消/麻醉开始后手术取消/取消手术的 `text`，无 text 记码名（原因未填写）、无质控记录记原因未记录，`rate` 分母为已取消总数。取消原因实际落点仍待院方确认（见第 4 节）

2. **documentRate**  
   - 全量 16798/18228≈92% 是「有麻醉单的手术占比」，不是完成率；代码注释已标明，前端展示需带口径说明

3. **数据时间窗**  
   - 真实数据 max createTime=2026-11-25，系统日=2026-12-24  
   - 无种子时 d7 全 0、d30 仅 28；**院方实测需用业务日而非演示机日期**

4. **双人交接**  
   - 默认口令账号仅黄勇智一人；跨人确认需第二个 MD5(123456) 账号或接统一认证

5. **会话令牌**  
   - 旧 `integration_report.txt` 含 token/患者信息 → 已加入 `.gitignore`，禁止提交

## 4. 未覆盖 / 下一步

- [ ] 小程序真机与订阅消息（`platform/config` 仍 wechatMiniEnabled=false）
- [ ] 取消原因字段口径院方确认
- [ ] 第二医护账号跑双人交接
- [ ] 用业务日窗口复跑统计（非演示机当天）
- [x] 联调数据清理脚本入库：`server/cleanup_test_data.js`（默认 dry-run 只统计，`APPLY=true` 才真删；仅限演示/测试库）
