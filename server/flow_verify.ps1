# 完整业务流程联调 + 统计对账
$ErrorActionPreference = "Continue"
$base = "http://localhost:8080"
$report = @()
function Log($msg) { Write-Host $msg; $script:report += [string]$msg }
function Get-Json($url, $token) {
  try {
    $wc = New-Object System.Net.WebClient
    $wc.Encoding = [System.Text.Encoding]::UTF8
    if ($token) { $wc.Headers.Add("X-Token", $token) }
    $raw = $wc.DownloadString($url)
    return @{ ok = $true; data = ($raw | ConvertFrom-Json); raw = $raw }
  } catch {
    $body = ""
    try { $sr = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream(), [System.Text.Encoding]::UTF8); $body = $sr.ReadToEnd() } catch {}
    return @{ ok = $false; error = $_.Exception.Message; body = $body }
  }
}
function Post-Json($url, $jsonBody, $token) {
  try {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($jsonBody)
    $req = [System.Net.HttpWebRequest]::Create($url)
    $req.Method = "POST"; $req.ContentType = "application/json; charset=utf-8"; $req.ContentLength = $bytes.Length
    if ($token) { $req.Headers.Add("X-Token", $token) }
    $rs = $req.GetRequestStream(); $rs.Write($bytes, 0, $bytes.Length); $rs.Close()
    $resp = $req.GetResponse()
    $sr = New-Object System.IO.StreamReader($resp.GetResponseStream(), [System.Text.Encoding]::UTF8)
    $raw = $sr.ReadToEnd(); $sr.Close()
    return @{ ok = $true; data = ($raw | ConvertFrom-Json); raw = $raw }
  } catch {
    $body = ""
    try { $sr = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream(), [System.Text.Encoding]::UTF8); $body = $sr.ReadToEnd() } catch {}
    return @{ ok = $false; error = $_.Exception.Message; body = $body }
  }
}

Log "=== A login ==="
# 登录只认工号/登录名（不再支持姓名登录）：联调前设置 $env:STAFF_LOGIN_NAME / $env:STAFF_PASSWORD
$staffLogin = if ($env:STAFF_LOGIN_NAME) { $env:STAFF_LOGIN_NAME } else { "黄勇智" }
$staffPwd = if ($env:STAFF_PASSWORD) { $env:STAFF_PASSWORD } else { "123456" }
$loginBody = @{ loginName = $staffLogin; password = $staffPwd } | ConvertTo-Json -Compress
$login = Post-Json "$base/api/staff/login" $loginBody
if (-not $login.ok -or $login.data.code -ne 0) { Log "LOGIN FAIL $($login.raw)"; exit 1 }
$st = $login.data.data.token
Log "staff token ok"

Log "=== B today (expect seeded schedule) ==="
$t = Get-Json "$base/api/staff/today" $st
$d = $t.data.data
Log "total=$($d.total) done=$($d.done) inProgress=$($d.inProgress) pending=$($d.pending) urgent=$($d.urgent) rate=$($d.completionRate)"
foreach ($row in $d.list) { Log "  ROW $($row.operRoom) $($row.name) $($row.phaseLabel) urgent=$($row.urgent)" }

Log "=== C emergency ==="
$e = Get-Json "$base/api/staff/emergency" $st
Log "emergency total=$($e.data.data.total)"
foreach ($row in $e.data.data.list) { Log "  EM $($row.name) $($row.operName)" }

Log "=== D schedule date ==="
$sch = Get-Json "$base/api/staff/schedule" $st
Log "schedule total=$($sch.data.data.total) date=$($sch.data.data.date)"

Log "=== E visits list ==="
$v = Get-Json "$base/api/staff/visits" $st
Log "pending=$($v.data.data.pendingCount) surveyPending=$($v.data.data.surveyPendingCount) list=$($v.data.data.list.Count)"
foreach ($row in $v.data.data.list) { Log "  VIS $($row.name) visit=$($row.visitStatus) survey=$($row.surveySubmitted)" }

Log "=== F assign + record visit (联调患者戊) ==="
$oper5 = "a10000000000000000000005"
$as = Post-Json "$base/api/staff/patients/$oper5/visits/assign" '{"assignee":"黄勇智"}' $st
Log "assign: $($as.raw)"
$rc = Post-Json "$base/api/staff/patients/$oper5/visits/record" '{"status":"done","note":"联调访视完成"}' $st
Log "record: $($rc.raw)"
$v2 = Get-Json "$base/api/staff/visits?status=done" $st
Log "after done list=$($v2.data.data.list.Count) pending=$($v2.data.data.pendingCount)"

Log "=== G handover create + confirm ==="
$ho = Post-Json "$base/api/staff/handovers" '{"toStaff":"联调接收人","shiftDate":"","note":"联调交接","items":[{"title":"联调事项1","detail":"患者甲术后观察","priority":"high","operId":"a10000000000000000000001"}]}' $st
Log "create: $($ho.raw)"
$hoId = $null
if ($ho.ok -and $ho.data.code -eq 0) { $hoId = $ho.data.data.id }
if ($hoId) {
  $cf = Post-Json "$base/api/staff/handovers/$hoId/confirm" '{}' $st
  Log "confirm: $($cf.raw)"
}
$hol = Get-Json "$base/api/staff/handovers" $st
Log "list pendingIn=$($hol.data.data.pendingInCount) list=$($hol.data.data.list.Count)"

Log "=== H notifications + process ==="
$nt = Get-Json "$base/api/staff/notifications" $st
Log "notif count=$($nt.data.data.list.Count)"
foreach ($n in $nt.data.data.list) { Log "  N [$($n.level)] $($n.title)" }
if ($nt.data.data.list.Count -gt 0) {
  $nid = $nt.data.data.list[0].id
  $pr = Post-Json "$base/api/staff/notifications/$nid/process" '{"action":"ack"}' $st
  Log "process: $($pr.raw)"
}

Log "=== I preop checks ==="
$ck = Get-Json "$base/api/staff/patients/a10000000000000000000001/checks" $st
Log "checks: $($ck.raw)"
$save = Post-Json "$base/api/staff/patients/a10000000000000000000001/checks" '{"item":"麻醉方式知情","checked":true}' $st
Log "save: $($save.raw)"
$ck2 = Get-Json "$base/api/staff/patients/a10000000000000000000001/checks" $st
Log "after: $($ck2.raw)"

Log "=== J patient bind + survey + family ==="
$bind = Post-Json "$base/api/patient/bind" '{"visitID":"TEST000003","name":"联调患者丙","idCardLast4":"0003"}' $null
Log "bind: $($bind.raw)"
$pat = $null
if ($bind.ok -and $bind.data.code -eq 0) { $pat = $bind.data.data.token }
if ($pat) {
  $sv = Post-Json "$base/api/patient/surveys" '{"operId":"a10000000000000000000003","painScore":2,"comment":"联调第二次"}' $pat
  Log "survey: $($sv.raw)"
  $tasks = Get-Json "$base/api/patient/surveys/tasks" $pat
  Log "tasks: $($tasks.raw)"
  $fs = Post-Json "$base/api/patient/family-shares" '{"operId":"a10000000000000000000003","scope":"progress"}' $pat
  Log "share: $($fs.raw)"
}

Log "=== K stats days=7 (after seed) ==="
$s7 = Get-Json "$base/api/staff/stats?days=7" $st
if ($s7.ok) {
  $d = $s7.data.data
  Log "periodTotal=$($d.periodOperationTotal) postop=$($d.periodPostopTotal) cancelTotal=$($d.cancelTotal) today=$($d.todaySchedule)"
  foreach ($m in $d.metrics) { Log "M $($m.key) n=$($m.numerator) d=$($m.denominator) r=$($m.rate)" }
  foreach ($x in $d.deptVolume) { Log "D $($x.dept)=$($x.count)" }
  $nz = @($d.dailyVolume | Where-Object { $_.count -gt 0 })
  Log "daily nz=$($nz.Count)/$($d.dailyVolume.Count)"
  foreach ($x in $nz) { Log "  DAY $($x.date)=$($x.count)" }
}

Log "=== L my-cases ==="
$mc = Get-Json "$base/api/staff/my-cases" $st
Log "my-cases total=$($mc.data.data.total)"
foreach ($row in $mc.data.data.list) { Log "  MC $($row.name) $($row.operName)" }

Log "=== DONE ==="
$enc = New-Object System.Text.UTF8Encoding $true
[System.IO.File]::WriteAllLines("D:\surgery-mobile\server\flow_verify_report.txt", $report, $enc)
