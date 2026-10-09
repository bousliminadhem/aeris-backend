param(
  [string]$MySqlExe = 'C:\wamp64\bin\mysql\mysql8.4.7\bin\mysql.exe'
)
$ErrorActionPreference = 'Stop'
$apiDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$projectDir = Split-Path -Parent $apiDir
$localEnv = Join-Path $apiDir 'local-env.ps1'
if (Test-Path -LiteralPath $localEnv) { throw 'Local credentials already exist. Refusing to overwrite them.' }
if (-not (Test-Path -LiteralPath $MySqlExe)) { throw "MySQL client not found at $MySqlExe. Pass -MySqlExe with your WAMP mysql.exe path." }
$dbPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
$doctorPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(12))
$patientPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(12))
$adminPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(12))
$jwtSecret = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$sql = "CREATE DATABASE IF NOT EXISTS aeris_demo CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; CREATE USER IF NOT EXISTS 'aeris_demo'@'localhost' IDENTIFIED BY '$dbPassword'; ALTER USER 'aeris_demo'@'localhost' IDENTIFIED BY '$dbPassword'; GRANT SELECT,INSERT,UPDATE,DELETE,CREATE,ALTER,INDEX,REFERENCES ON aeris_demo.* TO 'aeris_demo'@'localhost';"
& $MySqlExe --protocol=tcp --host=127.0.0.1 --port=3306 --user=root --execute=$sql
if ($LASTEXITCODE -ne 0) { throw 'MySQL setup failed. Check the WAMP MySQL service and root access.' }
@(
  "`$env:AERIS_DB_PASSWORD='$dbPassword'",
  "`$env:AERIS_DOCTOR_PASSWORD='$doctorPassword'",
  "`$env:AERIS_PATIENT_PASSWORD='$patientPassword'",
  "`$env:AERIS_ADMIN_PASSWORD='$adminPassword'",
  "`$env:AERIS_JWT_SECRET='$jwtSecret'"
) | Set-Content -LiteralPath $localEnv
@(
  'AERIS_ENABLE_DEMO_PROXY=true',
  'AERIS_API_URL=http://127.0.0.1:8088',
  'AERIS_AUTH_MODE=required'
) | Set-Content -LiteralPath (Join-Path $projectDir 'web\.env.local')
Write-Output 'Configured the synthetic WAMP database and ignored local API/web credentials.'
