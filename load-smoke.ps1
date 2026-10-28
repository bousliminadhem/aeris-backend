<#
AERIS load smoke — research-prototype pacing probe (NOT a benchmark).
Runs N mixed requests per scenario against the local API and prints p50/p95/max
and error counts. Usage: powershell -File .\load-smoke.ps1 [-Requests 200] [-Workers 8]
#>
param([int]$Requests = 200, [int]$Workers = 8)
$ErrorActionPreference = "Stop"
. $PSScriptRoot\local-env.ps1
$base = "http://127.0.0.1:8088/api/v1"
$origins = @{ "doctor" = $null; "patient" = $null; "admin" = $null }
foreach ($role in $origins.Keys) {
  $email = "$role@aeris.test"; $pass = $env:AERIS_$(($role.Substring(0,1).ToUpper() + $role.Substring(1)))_PASSWORD
  $origins[$role] = (Invoke-RestMethod -Method Post -Uri "$base/auth/login" -ContentType "application/json" -Body (@{ email = $email; password = $pass } | ConvertTo-Json)).accessToken
}
$scenarios = @(
  @{ name = "GET /doctor/me/encounters"; method = "GET"; uri = "$base/doctor/me/encounters"; role = "doctor" },
  @{ name = "GET /doctor/me/availability/day"; method = "GET"; uri = "$base/doctor/me/availability/day"; role = "doctor" },
  @{ name = "GET /doctors/me/directory"; method = "GET"; uri = "$base/doctors/me/directory"; role = "patient" },
  @{ name = "GET /patient/me/records"; method = "GET"; uri = "$base/patient/me/records"; role = "patient" },
  @{ name = "GET /admin/users"; method = "GET"; uri = "$base/admin/users"; role = "admin" }
)
"Per scenario: $Requests requests, $Workers workers"
$report = @()
foreach ($sc in $scenarios) {
  $headers = @{ Authorization = "Bearer $($origins[$sc.role])" }
  $times = New-Object System.Collections.Concurrent.ConcurrentBag[double]
  $errors = New-Object System.Collections.Concurrent.ConcurrentBag[int]
  1..$Workers | ForEach-Object -Parallel {
    $slice = [Math]::Ceiling($using:Requests / $using:Workers)
    foreach ($i in 1..$slice) {
      $sw = [System.Diagnostics.Stopwatch]::StartNew()
      try {
        $r = $null
        if ($using:sc.method -eq "GET") { $r = Invoke-WebRequest -Uri $using:sc.uri -Headers $using:headers -UseBasicParsing -TimeoutSec 15 }
        if ($r.StatusCode -ge 400) { $null = $errors.Add(1) }
      } catch { $null = $errors.Add(1) }
      $sw.Stop(); $null = $times.Add($sw.Elapsed.TotalMilliseconds)
      Start-Sleep -Milliseconds 8
    }
  } -ThrottleLimit $Workers 2>$null
  if ($?) { } else {
    # PS5.1 fallback (no ForEach-Object -Parallel): sequential
    foreach ($i in 1..$Requests) {
      $sw = [System.Diagnostics.Stopwatch]::StartNew()
      try {
        $r = Invoke-WebRequest -Uri $sc.uri -Headers $headers -UseBasicParsing -TimeoutSec 15
        if ($r.StatusCode -ge 400) { $null = $errors.Add(1) }
      } catch { $null = $errors.Add(1) }
      $sw.Stop(); $null = $times.Add($sw.Elapsed.TotalMilliseconds)
      Start-Sleep -Milliseconds 8
    }
  }
  $sorted = $times | Sort-Object
  $p50 = [Math]::Round($sorted[[Math]::Floor($sorted.Count * 0.5)], 1)
  $p95 = [Math]::Round($sorted[[Math]::Floor($sorted.Count * 0.95)], 1)
  $max = [Math]::Round($sorted[-1], 1)
  $line = "{0,-38} n={1,4} p50={2,7}ms p95={3,7}ms max={4,7}ms errors={5}" -f $sc.name, $sorted.Count, $p50, $p95, $max, ($errors | Measure-Object -Sum).Sum
  $line; $report += $line
}
$report | Out-File "$PSScriptRoot\load-smoke-last.txt" -Encoding utf8
"Wrote load-smoke-last.txt"
