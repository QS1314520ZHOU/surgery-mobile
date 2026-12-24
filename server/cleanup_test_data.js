// 联调测试数据清理脚本：与 seed_test_data.js 对应。
//
// ⚠️ 仅限本地演示 / 测试库，禁止在生产库执行。会删除 ORDB 中带「联调」前缀的
// 手术及应用库 surgery_mobile 中对应 operId / visitID 的记录。
//
// 默认 dry-run：只打印将删除的数量，不删任何数据。
// 真删需显式开启（二选一）：
//   mongosh "mongodb://127.0.0.1:27017/ORDB" --eval "var APPLY = true" --file server/cleanup_test_data.js
//   （或在 mongosh 交互中先执行 APPLY = true 再 load 本文件；支持 --apply 参数的环境亦可）
//
// 不清理：audit_logs（审计留痕）、staff_sessions、knowledge_entries、quality_issues
// （与联调手术无 operId 关联，如需清理请人工核对后单独处理）。

const APPLY_ON = (typeof APPLY !== 'undefined' && APPLY === true)
  || (typeof process !== 'undefined' && process.argv
      && process.argv.indexOf('--apply') >= 0);

const ordb = db.getSiblingDB('ORDB');
const app = db.getSiblingDB('surgery_mobile');

// seed_test_data.js 固定 operId（a1…001–005），与按「联调」前缀发现的手术取并集
const SEED_OPER_IDS = [
  'a10000000000000000000001', 'a10000000000000000000002',
  'a10000000000000000000003', 'a10000000000000000000004',
  'a10000000000000000000005'
];

const seedOps = ordb.operation
  .find({ 'patient.name': { $regex: '^联调' } }, { _id: 1, visitID: 1 })
  .toArray();
const operIds = Array.from(new Set(
  SEED_OPER_IDS.concat(seedOps.map(function (op) { return String(op._id); }))));
const visitIDs = Array.from(new Set(
  seedOps.map(function (op) { return op.visitID; }).filter(Boolean)
    .concat(SEED_OPER_IDS.map(function (id) { return 'TEST' + id.slice(-6); }))));

print('=== 联调数据清理 ' + (APPLY_ON ? '(APPLY 真删)' : '(dry-run，只统计不删除)') + ' ===');
print('operIds: ' + operIds.join(', '));
print('visitIDs: ' + visitIDs.join(', '));

let total = 0;
function clean(label, collection, filter) {
  const n = collection.countDocuments(filter);
  total += n;
  if (APPLY_ON && n > 0) {
    const r = collection.deleteMany(filter);
    print(label + ': 删除 ' + r.deletedCount);
  } else {
    print(label + ': 将删除 ' + n);
  }
}

// ORDB（演示库）：联调手术 + 麻醉单
clean('ORDB.operation', ordb.operation, {
  $or: [
    { 'patient.name': { $regex: '^联调' } },
    { _id: { $in: operIds.map(function (id) { return ObjectId(id); }) } }
  ]
});
clean('ORDB.mazuiDan', ordb.mazuiDan, { operId: { $in: operIds } });

// 应用库：按 operId 关联的集合
[
  'preop_checks', 'patient_surveys', 'staff_visit_records', 'family_shares',
  'preop_questionnaires', 'prep_publications', 'prep_acknowledgements',
  'rehab_diary', 'staff_summary_drafts'
].forEach(function (name) {
  clean('surgery_mobile.' + name, app.getCollection(name),
    { operId: { $in: operIds } });
});

// 应用库：按 visitID 关联的集合（绑定 / 消息已读与回执 / 咨询留言）
['bindings', 'patient_message_reads', 'patient_message_acks', 'consult_messages']
  .forEach(function (name) {
    clean('surgery_mobile.' + name, app.getCollection(name), {
      $or: [{ visitID: { $in: visitIDs } }, { operId: { $in: operIds } }]
    });
  });

// 应用库：联调交接班（seed 清理同口径：备注含「联调」）
clean('surgery_mobile.staff_handovers', app.staff_handovers,
  { note: { $regex: '联调' } });

print('=== 合计 ' + (APPLY_ON ? '已删除 ' : '将删除 ') + total + ' 条 ===');
if (!APPLY_ON) {
  print('dry-run 未删除任何数据；确认无误后加 APPLY=true 重新执行真删。');
}
