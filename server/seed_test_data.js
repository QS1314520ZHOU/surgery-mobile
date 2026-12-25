// 联调测试数据：仅写入本地演示库，名称带「联调」前缀便于清理
//
// ⚠️ 会直写 ORDB（删除并重建「联调」前缀手术），禁止在生产库执行。
// 默认 dry-run：只打印将写入的数量，不写任何数据。真写需显式开启：
//   mongosh "mongodb://127.0.0.1:27017/ORDB" --eval "var APPLY = true" --file server/seed_test_data.js
const APPLY_ON = (typeof APPLY !== 'undefined' && APPLY === true)
  || (typeof process !== 'undefined' && process.argv
      && process.argv.indexOf('--apply') >= 0);
if (!APPLY_ON) {
  print('DRY-RUN: 未设置 APPLY=true，不写入任何数据。');
  print('将删除 ORDB 中「联调」前缀旧数据并写入 5 台联调手术 + 应用库记录。');
  quit(0);
}
const ordb = db.getSiblingDB('ORDB');
const app = db.getSiblingDB('surgery_mobile');

// 清理旧联调数据
ordb.operation.deleteMany({'patient.name': {$regex: '^联调'}});
ordb.mazuiDan.deleteMany({operId: {$in: [
  'a10000000000000000000001','a10000000000000000000002','a10000000000000000000003'
]}});
app.preop_checks.deleteMany({operId: {$regex: '^a1000000'}});
app.patient_surveys.deleteMany({operId: {$regex: '^a1000000'}});
app.staff_visit_records.deleteMany({operId: {$regex: '^a1000000'}});
app.staff_handovers.deleteMany({fromStaff: '黄勇智', note: {$regex: '联调'}});
print('cleaned old seed');

const now = new Date();
function at(h, m) {
  const d = new Date(now.getFullYear(), now.getMonth(), now.getDate(), h, m, 0);
  return d;
}

function baseOp(id, name, extra) {
  return Object.assign({
    _id: ObjectId(id),
    hospitalCode: 'BASELINEHOSPITAL',
    deptCode: 'SHOUSHUMAZUIDEPT',
    flag: 'valid',
    visitID: 'TEST' + id.slice(-6),
    patientID: 'T' + id.slice(-8),
    createTime: new Date(),
    patient: {
      name: name,
      sex: 'female',
      strAge: '45岁',
      yearAge: 45,
      socialId: '51000019900101' + id.slice(-4),
      weight: '60',
      height: '160',
      BMI: '23.4'
    },
    status: { flag: 'applied' },
    appliedInfo: {
      type: 'schedule',
      flag: '已安排',
      nishiOper: '联调测试手术',
      shuQianZhenDuan: '联调诊断',
      srcDeptName: '联调科室',
      srcDeptCode: 'TEST',
      mazuiMethodHis: '全身麻醉',
      operLevel: '一级',
      applyDoctorName: '联调医生'
    },
    schedule: {
      planTime: at(9, 0),
      operRoom: '99',
      operIndex: '1',
      flag: '已安排',
      mazuiMethod: '全身麻醉'
    },
    _class: 'cn.medigical.or.pojo.operation.Operation',
    lastEditTime: new Date(),
    syncToMySQLTime: new Date()
  }, extra || {});
}

// 1) 今日已排班
ordb.operation.insertOne(baseOp('a10000000000000000000001', '联调患者甲', {
  status: { flag: 'scheduled' },
  appliedInfo: Object.assign({}, {
    type: 'schedule', flag: '已安排', nishiOper: '联调腹腔镜检查',
    shuQianZhenDuan: '联调诊断A', srcDeptName: '联调科室', srcDeptCode: 'TEST',
    mazuiMethodHis: '全身麻醉', operLevel: '一级', applyDoctorName: '黄勇智'
  }),
  schedule: { planTime: at(10, 30), operRoom: '99', operIndex: '1', flag: '已安排', mazuiMethod: '全身麻醉' }
}));

// 2) 今日急诊 · 进行中
ordb.operation.insertOne(baseOp('a10000000000000000000002', '联调患者乙', {
  status: { flag: 'inRoom', inRoomTime: at(11, 0), mazuiStartTime: at(11, 10) },
  appliedInfo: Object.assign({}, {
    type: 'urgent', flag: '已安排', nishiOper: '联调急诊清创',
    shuQianZhenDuan: '联调外伤', srcDeptName: '联调科室', srcDeptCode: 'TEST',
    mazuiMethodHis: '静脉麻醉', operLevel: '二级', applyDoctorName: '黄勇智'
  }),
  schedule: { planTime: at(11, 0), operRoom: '99', operIndex: '2', flag: '已安排', mazuiMethod: '静脉麻醉' }
}));

// 3) 近几日术后（访视/随访对象）
ordb.operation.insertOne(baseOp('a10000000000000000000003', '联调患者丙', {
  status: { flag: 'shuHou', inRoomTime: at(-1, 8), outRoomTime: at(-1, 12) },
  appliedInfo: Object.assign({}, {
    type: 'schedule', flag: '已完成', nishiOper: '联调胆囊切除',
    shuQianZhenDuan: '联调胆石症', srcDeptName: '联调科室', srcDeptCode: 'TEST',
    mazuiMethodHis: '全身麻醉', operLevel: '二级', applyDoctorName: '黄勇智'
  }),
  schedule: { planTime: at(-1, 9), operRoom: '99', operIndex: '3', flag: '已完成', mazuiMethod: '全身麻醉' },
  createTime: at(-1, 7)
}));

// 4) 今日已取消
ordb.operation.insertOne(baseOp('a10000000000000000000004', '联调患者丁', {
  status: { flag: 'applied' },
  appliedInfo: Object.assign({}, {
    type: 'schedule', flag: '已取消', nishiOper: '联调取消术',
    shuQianZhenDuan: '联调', srcDeptName: '联调科室', srcDeptCode: 'TEST',
    mazuiMethodHis: '局麻', operLevel: '一级', applyDoctorName: '黄勇智'
  }),
  schedule: { planTime: at(14, 0), operRoom: '99', operIndex: '4', flag: '已取消', mazuiMethod: '局麻' }
}));

// 5) 今日已完成 + 麻醉单
ordb.operation.insertOne(baseOp('a10000000000000000000005', '联调患者戊', {
  status: { flag: 'shuHou', outRoomTime: at(8, 40) },
  appliedInfo: Object.assign({}, {
    type: 'schedule', flag: '已完成', nishiOper: '联调已完成术',
    shuQianZhenDuan: '联调', srcDeptName: '联调科室', srcDeptCode: 'TEST',
    mazuiMethodHis: '全身麻醉', operLevel: '一级', applyDoctorName: '黄勇智'
  }),
  schedule: { planTime: at(8, 0), operRoom: '99', operIndex: '5', flag: '已完成', mazuiMethod: '全身麻醉' },
  createTime: at(7, 30)
}));

ordb.mazuiDan.insertOne({
  _id: ObjectId('a1000000000000000000000a'),
  operId: 'a10000000000000000000005',
  visitID: 'TEST000005',
  patientID: 'Ta000005',
  mazuiHao: 'TEST-1',
  asa: 'Ⅱ',
  mazuiMethod: '全身麻醉(插管全麻)',
  bodyPosition: '仰卧位',
  shuQianJinShi: '是',
  mazuiXiaoGuo: 'Ⅰ',
  yishishoushu: '联调已完成术',
  shuhouzhenduan: '联调术后诊断',
  chuRuLiang: { zongShuRuLiang: '500', jingTiYe: '500' },
  flag: 'valid',
  _class: 'cn.medigical.or.pojo.mazuiDan.MazuiDan',
  lastEditTime: new Date()
});

// 应用库：术前核查（部分完成）
app.preop_checks.deleteMany({operId: 'a10000000000000000000001'});
['身份/腕带核对', '禁食禁饮确认', '过敏史复核'].forEach((item, i) => {
  app.preop_checks.insertOne({
    _id: 'chk-' + i + '-' + Date.now(),
    operId: 'a10000000000000000000001',
    item: item,
    checked: true,
    staffId: 'seed',
    staffName: '联调种子',
    updatedAt: new Date().toISOString()
  });
});

// 应用库：术后问卷（联调患者丙）
app.patient_surveys.deleteMany({operId: 'a10000000000000000000003'});
app.patient_surveys.insertOne({
  _id: 'svy-' + Date.now(),
  operId: 'a10000000000000000000003',
  visitID: 'TEST000003',
  name: '联调患者丙',
  painScore: 3,
  nausea: '无',
  mobility: '可自主活动',
  sleep: '尚可',
  comment: '联调随访反馈',
  submittedAt: new Date().toISOString()
});

// 应用库：访视 pending（联调患者戊术后）
app.staff_visit_records.deleteMany({operId: 'a10000000000000000000005'});
app.staff_visit_records.insertOne({
  _id: 'vis-' + Date.now(),
  operId: 'a10000000000000000000005',
  assignee: '黄勇智',
  status: 'pending',
  createdAt: new Date().toISOString(),
  updatedAt: new Date().toISOString()
});

print('=== seeded ===');
print('operation联调: ' + ordb.operation.countDocuments({'patient.name': {$regex: '^联调'}}));
print('mazuiDan TEST: ' + ordb.mazuiDan.countDocuments({operId: /^a1000000/}));
print('preop_checks: ' + app.preop_checks.countDocuments({operId: /^a1000000/}));
print('surveys: ' + app.patient_surveys.countDocuments({operId: /^a1000000/}));
print('visit_records: ' + app.staff_visit_records.countDocuments({operId: /^a1000000/}));
printjson(ordb.operation.find({'patient.name': {$regex: '^联调'}}, {
  'patient.name': 1, 'status.flag': 1, 'schedule.flag': 1, 'schedule.planTime': 1, 'appliedInfo.type': 1
}).toArray());
