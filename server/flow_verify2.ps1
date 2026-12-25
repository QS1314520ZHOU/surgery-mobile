# 修复后的流程补测 + 统计对账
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

# 登录只认工号/登录名（不再支持姓名登录）：联调前设置 $env:STAFF_LOGIN_NAME / $env:STAFF_PASSWORD
$staffLogin = if ($env:STAFF_LOGIN_NAME) { $env:STAFF_LOGIN_NAME } else { "黄勇智" }
$staffPwd = if ($env:STAFF_PASSWORD) { $env:STAFF_PASSWORD } else { "123456" }
$loginBody = @{ loginName = $staffLogin; password = $staffPwd } | ConvertTo-Json -Compress
$login = Post-Json "$base/api/staff/login" $loginBody
$st = $login.data.data.token
Log "token ok"

Log "=== visits assign/record CORRECT PATH ==="
$oper5 = "a10000000000000000000005"
$as = Post-Json "$base/api/staff/visits/$oper5/assign" '{"assignee":"黄勇智"}' $st
Log "assign: $($as.raw)"
$rc = Post-Json "$base/api/staff/visits/$oper5/record" '{"status":"done","note":"联调访视完成"}' $st
Log "record: $($rc.raw)"
$v = Get-Json "$base/api/staff/visits" $st
Log "visits pending=$($v.data.data.pendingCount) list=$($v.data.data.list.Count)"
foreach ($row in $v.data.data.list) {
  Log "  patientName=$($row.patientName) visit=$($row.visitStatus) survey=$($row.surveySubmitted) surgery=$($row.surgeryName)"
}

Log "=== handover self-confirm ==="
$ho = Post-Json "$base/api/staff/handovers" '{"toStaff":"黄勇智","note":"联调自交接","items":[{"title":"联调交接事项","detail":"甲患者观察","priority":"normal"}]}' $st
Log "create: $($ho.raw)"
$hoId = $null
if ($ho.ok -and $ho.data.code -eq 0) { $hoId = $ho.data.data.id }
if ($hoId) {
  $cf = Post-Json "$base/api/staff/handovers/$hoId/confirm" '{}' $st
  Log "confirm: $($cf.raw)"
}
$hol = Get-Json "$base/api/staff/handovers?box=in" $st
Log "box=in pendingIn=$($hol.data.data.pendingInCount)"
foreach ($h in $hol.data.data.list) { Log "  HO $($h.status) $($h.fromStaff)->$($h.toStaff)" }

Log "=== notifications after visit done ==="
$nt = Get-Json "$base/api/staff/notifications" $st
Log "count=$($nt.data.data.list.Count)"
foreach ($n in $nt.data.data.list) { Log "  [$($n.level)] $($n.title)" }

Log "=== stats days=7 metrics ==="
$s7 = Get-Json "$base/api/staff/stats?days=7" $st
$d = $s7.data.data
Log "period=$($d.periodOperationTotal) postop=$($d.periodPostopTotal) cancelTotal=$($d.cancelTotal)"
foreach ($m in $d.metrics) { Log "$($m.key) n=$($m.numerator) d=$($m.denominator) r=$($m.rate)" }

Log "=== stats days=14/30 volume sanity ==="
$s14 = Get-Json "$base/api/staff/stats?days=14" $st
$s30 = Get-Json "$base/api/staff/stats?days=30" $st
Log "d7=$($d.periodOperationTotal) d14=$($s14.data.data.periodOperationTotal) d30=$($s30.data.data.periodOperationTotal)"

Log "=== DONE ==="
$enc = New-Object System.Text.UTF8Encoding $true
[System.IO.File]::WriteAllLines("D:\surgery-mobile\server\flow_verify2_report.txt", $report, $enc)
