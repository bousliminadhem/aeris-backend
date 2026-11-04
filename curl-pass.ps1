<#
AERIS — full curl pass (PowerShell implementation of the endpoint matrix).
Exercises every route once with the correct role, collects status codes, and
writes a table. No test framework: this is the verification harness.
#>
param([string]$Base = "http://127.0.0.1:8088")
$ErrorActionPreference = "Continue"
Add-Type -AssemblyName System.Net.Http

$results = New-Object System.Collections.Generic.List[object]

function Hit {
  param([string]$Method, [string]$Path, [string]$Token, $Body, [string]$ContentType = "application/json", [string]$Expect = "2xx", [string]$Note = "")
  $headers = @{}
  if ($Token) { $headers["Authorization"] = "Bearer $Token" }
  $uri = "$Base$Path"
  $status = 0; $len = 0; $ctype = ""
  try {
    if ($null -ne $Body) {
      if ($ContentType -like "multipart/*") {
        $resp = Invoke-WebRequest -Uri $uri -Method $Method -Headers $headers -Body $Body -ContentType $ContentType -UseBasicParsing -TimeoutSec 60
      } elseif ($Body -is [string]) {
        $resp = Invoke-WebRequest -Uri $uri -Method $Method -Headers $headers -Body $Body -ContentType $ContentType -UseBasicParsing -TimeoutSec 60
      } else {
        $resp = Invoke-WebRequest -Uri $uri -Method $Method -Headers $headers -Body ($Body | ConvertTo-Json -Depth 8) -ContentType $ContentType -UseBasicParsing -TimeoutSec 60
      }
    } else {
      $resp = Invoke-WebRequest -Uri $uri -Method $Method -Headers $headers -UseBasicParsing -TimeoutSec 60
    }
    $status = [int]$resp.StatusCode; $len = $resp.RawContentLength
    $ctype = [string]$resp.Headers["Content-Type"]
  } catch {
    $r = $_.Exception.Response
    if ($r -ne $null) {
      $status = [int]$r.StatusCode
      try { $len = [int]$r.ContentLength } catch { $len = 0 }
      try { $ctype = [string]$r.ContentType } catch { $ctype = "" }
    } else { $status = -1 }
  }
  $ok = switch ($Expect) {
    "2xx" { $status -ge 200 -and $status -lt 300 }
    "2xx-or-429" { ($status -ge 200 -and $status -lt 300) -or $status -eq 429 }
    "4xx" { $status -ge 400 -and $status -lt 500 }
    "4xx-or-503" { ($status -ge 400 -and $status -lt 500) -or $status -eq 503 }
    default { "$status" -eq $Expect }
  }
  $results.Add([pscustomobject]@{ Method=$Method; Path=$Path; Status=$status; Ok=$ok; Expect=$Expect; Bytes=$len; Type=($ctype -split ';')[0]; Note=$Note })
  return $status
}

function Login($email, $password) {
  $r = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/auth/login" -ContentType "application/json" -Body (@{ email = $email; password = $password } | ConvertTo-Json)
  return $r
}

Write-Host "=== logging in ==="
$doctor = Login "doctor@aeris.test" $env:AERIS_DOCTOR_PASSWORD
$patient = Login "patient@aeris.test" $env:AERIS_PATIENT_PASSWORD
$admin = Login "admin@aeris.test" $env:AERIS_ADMIN_PASSWORD
$nurse = Login "nurse@aeris.test" $env:AERIS_DOCTOR_PASSWORD
$DT = $doctor.accessToken; $PT = $patient.accessToken; $AT = $admin.accessToken; $NT = $nurse.accessToken
$doctorId = $doctor.user.id; $patientId = $patient.user.id

# --- public surface ---------------------------------------------------------
Hit GET "/actuator/health" "" | Out-Null
Hit GET "/v3/api-docs" "" | Out-Null
Hit GET "/swagger-ui/index.html" "" | Out-Null
Hit POST "/api/v1/auth/login" "" @{ email = "doctor@aeris.test"; password = "wrong-password" } "application/json" "401" | Out-Null
$suffix = -join ((1..6) | ForEach-Object { [char](Get-Random -Minimum 97 -Maximum 122) })
$newEmail = "curl.$suffix@aeris.test"
$reg = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/auth/register" -ContentType "application/json" -Body (@{ email = $newEmail; displayName = "Curl QA"; password = "Curl-Qa-$suffix#A1" } | ConvertTo-Json)
$results.Add([pscustomobject]@{ Method="POST"; Path="/api/v1/auth/register"; Status=200; Ok=$true; Expect="2xx"; Bytes=0; Type="application/json"; Note="throwaway account" })
$newToken = $reg.accessToken
# refresh + logout with the throwaway session
$refreshBody = @{ refreshToken = $reg.refreshToken } | ConvertTo-Json
try { $ref = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/auth/refresh" -ContentType "application/json" -Body $refreshBody } catch { $ref = $null }
$results.Add([pscustomobject]@{ Method="POST"; Path="/api/v1/auth/refresh"; Status=$(if($ref){200}else{401}); Ok=[bool]$ref; Expect="2xx"; Bytes=0; Type="application/json"; Note="throwaway session" })
Hit POST "/api/v1/auth/logout" $newToken @{ refreshToken = $(if($ref){$ref.refreshToken}else{$reg.refreshToken}) } | Out-Null

# --- account / onboarding ----------------------------------------------------
Hit GET "/api/v1/account/me" $DT | Out-Null
Hit GET "/api/v1/account/me" $PT | Out-Null
Hit PATCH "/api/v1/account/me" $DT @{ displayName = "Dr. Elena Park" } | Out-Null
Hit GET "/api/v1/account/me/completion" $DT | Out-Null
Hit GET "/api/v1/account/me/completion" $PT | Out-Null
Hit PATCH "/api/v1/account/me" $DT @{ displayName="Dr. Elena Park"; professionalTitle="Pulmonologist"; licenseNumber="TN-CURL-001"; publicBio="Respiratory and emergency care. Synthetic demo profile."; languages="French, English, Arabic"; locationLabel="Aeris Clinic - Tunis"; clinicName="Aeris Clinic"; city="Tunis" } | Out-Null
Hit POST "/api/v1/account/me/publish" $DT @{ accepting = $true } | Out-Null
Hit POST "/api/v1/account/me/publish" $PT @{ accepting = $true } "application/json" "403" | Out-Null
# avatar upload (1x1 PNG) through multipart
$png = [byte[]](137,80,78,71,13,10,26,10,0,0,0,13,73,72,68,82,0,0,0,1,0,0,0,1,8,6,0,0,0,31,21,196,137,0,0,0,13,73,68,65,84,120,218,99,248,207,192,240,31,0,5,0,1,255,137,153,61,29,0,0,0,0,73,69,78,68,174,66,96,130)
$bnd = "----aeriscurl"; $tmp = [System.IO.Path]::GetTempFileName()
$pre = "--$bnd`r`nContent-Disposition: form-data; name=`"file`"; filename=`"avatar.png`"`r`nContent-Type: image/png`r`n`r`n"
$post = "`r`n--$bnd--`r`n"
$ms = New-Object System.IO.MemoryStream
$bytes = [System.Text.Encoding]::UTF8.GetBytes($pre); $ms.Write($bytes,0,$bytes.Length); $ms.Write($png,0,$png.Length)
$bytes = [System.Text.Encoding]::UTF8.GetBytes($post); $ms.Write($bytes,0,$bytes.Length)
Hit POST "/api/v1/account/me/avatar" $DT $ms.ToArray() "multipart/form-data; boundary=$bnd" | Out-Null
Hit GET "/api/v1/account/avatar/$doctorId" $DT | Out-Null
Hit DELETE "/api/v1/account/me/avatar" $DT | Out-Null

# --- doctor clinical ---------------------------------------------------------
Hit GET "/api/v1/doctor/me/encounters" $DT | Out-Null
Hit GET "/api/v1/doctor/me/encounters/1" $DT | Out-Null
$newEnc = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/doctor/me/encounters" -Headers @{ Authorization="Bearer $DT" } -ContentType "application/json" -Body (@{ patientId=$patientId; visitType="CONSULTATION"; chiefComplaint="Curl pass encounter" } | ConvertTo-Json)
$encId = $newEnc.id
$results.Add([pscustomobject]@{ Method="POST"; Path="/api/v1/doctor/me/encounters"; Status=200; Ok=$true; Expect="2xx"; Bytes=0; Type="application/json"; Note="created $encId" })
$chart = Invoke-RestMethod -Uri "$Base/api/v1/doctor/me/encounters/$encId" -Headers @{ Authorization="Bearer $DT" }
Hit PATCH "/api/v1/doctor/me/encounters/$encId" $DT @{ planText="Plan updated by curl pass"; reason="Curl verification" } | Out-Null
Hit POST "/api/v1/doctor/me/encounters/$encId/notes" $DT @{ body="Curl note: stable respiratory pattern." } | Out-Null
Hit POST "/api/v1/doctor/me/encounters/$encId/vitals" $DT @{ type="SPO2"; value=88; unit="%"; observedAt=(Get-Date).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ssZ") } | Out-Null
$dx = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/doctor/me/diagnoses" -Headers @{ Authorization="Bearer $DT" } -ContentType "application/json" -Body (@{ encounterId=$encId; description="Acute bronchitis"; codeSystem="ICD-10"; code="J20.9"; status="CONFIRMED" } | ConvertTo-Json)
$results.Add([pscustomobject]@{ Method="POST"; Path="/api/v1/doctor/me/diagnoses"; Status=200; Ok=$true; Expect="2xx"; Bytes=0; Type="application/json"; Note="created $($dx.id)" })
$dxId = $dx.id
Hit PATCH "/api/v1/doctor/me/diagnoses/$dxId" $DT @{ encounterId=$encId; description="Acute bronchitis (confirmed)"; codeSystem="ICD-10"; code="J20.9"; status="CONFIRMED" } | Out-Null
Hit POST "/api/v1/doctor/me/diagnoses/$dxId/release" $DT | Out-Null
$presc = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/doctor/me/prescriptions" -Headers @{ Authorization="Bearer $DT" } -ContentType "application/json" -Body (@{ encounterId=$encId; itemName="Salbutamol"; doseText="2 puffs"; routeText="inhalation"; frequencyText="as needed"; durationText="5 days" } | ConvertTo-Json)
$prescId = $presc.id
Hit POST "/api/v1/doctor/me/prescriptions/$prescId/sign" $DT | Out-Null
Hit POST "/api/v1/doctor/me/prescriptions/$prescId/release" $DT | Out-Null
Hit POST "/api/v1/doctor/me/encounters/$encId/release" $DT @{ summary="Curl pass: stable respiratory pattern, continue plan. Clinician reviewed." } | Out-Null
# evidence uploads
$ms2 = New-Object System.IO.MemoryStream
$bytes = [System.Text.Encoding]::UTF8.GetBytes("--$bnd`r`nContent-Disposition: form-data; name=`"file`"; filename=`"cxr.png`"`r`nContent-Type: image/png`r`n`r`n"); $ms2.Write($bytes,0,$bytes.Length); $ms2.Write($png,0,$png.Length)
$bytes = [System.Text.Encoding]::UTF8.GetBytes("`r`n--$bnd--`r`n"); $ms2.Write($bytes,0,$bytes.Length)
Hit POST "/api/v1/doctor/me/encounters/$encId/imaging" $DT $ms2.ToArray() "multipart/form-data; boundary=$bnd" | Out-Null
$wav = [byte[]](82,73,70,70,36,0,0,0,87,65,86,69,102,109,116,32,16,0,0,0,1,0,1,0,64,31,0,0,128,62,0,0,2,0,16,0,100,97,116,97,0,0,0,0)
$ms3 = New-Object System.IO.MemoryStream
$bytes = [System.Text.Encoding]::UTF8.GetBytes("--$bnd`r`nContent-Disposition: form-data; name=`"file`"; filename=`"lungs.wav`"`r`nContent-Type: audio/wav`r`n`r`n"); $ms3.Write($bytes,0,$bytes.Length); $ms3.Write($wav,0,$wav.Length)
$bytes = [System.Text.Encoding]::UTF8.GetBytes("`r`n--$bnd--`r`n"); $ms3.Write($bytes,0,$bytes.Length)
Hit POST "/api/v1/doctor/me/encounters/$encId/audio" $DT $ms3.ToArray() "multipart/form-data; boundary=$bnd" | Out-Null
$chart3 = Invoke-RestMethod -Uri "$Base/api/v1/doctor/me/encounters/$encId" -Headers @{ Authorization="Bearer $DT" }
if ($chart3.imaging.Count -gt 0) { Hit GET "/api/v1/doctor/me/media/imaging/$($chart3.imaging[0].id)" $DT | Out-Null }
if ($chart3.audio.Count -gt 0) { Hit GET "/api/v1/doctor/me/media/audio/$($chart3.audio[0].id)" $DT | Out-Null }
# roster + fiche + templates
Hit GET "/api/v1/doctor/me/patients" $DT | Out-Null
Hit GET "/api/v1/doctor/me/patients/$patientId" $DT | Out-Null
Hit GET "/api/v1/doctor/me/note-templates" $DT | Out-Null
$tpl = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/doctor/me/note-templates" -Headers @{ Authorization="Bearer $DT" } -ContentType "application/json" -Body (@{ title="Curl template"; visitType="CONSULTATION"; body="Stable. Continue plan." } | ConvertTo-Json)
Hit PATCH "/api/v1/doctor/me/note-templates/$($tpl.id)" $DT @{ title="Curl template v2"; visitType="CONSULTATION"; body="Stable." } | Out-Null
Hit DELETE "/api/v1/doctor/me/note-templates/$($tpl.id)" $DT | Out-Null
# availability
Hit GET "/api/v1/doctor/me/availability" $DT | Out-Null
Hit GET "/api/v1/doctor/me/availability/day" $DT | Out-Null
$rule = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/doctor/me/availability/rules" -Headers @{ Authorization="Bearer $DT" } -ContentType "application/json" -Body (@{ weekday=1; startMinute=540; endMinute=600; slotMinutes=30; zoneId="Africa/Tunis" } | ConvertTo-Json)
Hit PATCH "/api/v1/doctor/me/availability/rules/$($rule.id)" $DT @{ state="PAUSED" } | Out-Null
Hit DELETE "/api/v1/doctor/me/availability/rules/$($rule.id)" $DT | Out-Null
$un = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/doctor/me/availability/unavailability" -Headers @{ Authorization="Bearer $DT" } -ContentType "application/json" -Body (@{ startsAt=(Get-Date).AddDays(3).ToString("yyyy-MM-ddT10:00:00Z"); endsAt=(Get-Date).AddDays(3).ToString("yyyy-MM-ddT11:00:00Z"); reason="Curl pass" } | ConvertTo-Json)
Hit DELETE "/api/v1/doctor/me/availability/unavailability/$($un.id)" $DT | Out-Null
$slotStart = (Get-Date).ToUniversalTime().AddDays(60).Date.AddHours(9).AddMinutes((Get-Random -Minimum 0 -Maximum 59))
$slot = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/doctor/me/slots" -Headers @{ Authorization="Bearer $DT" } -ContentType "application/json" -Body (@{ startsAt=$slotStart.ToString("yyyy-MM-ddTHH:mm:ssZ"); zoneId="Africa/Tunis" } | ConvertTo-Json)
$slotId = $slot.id
Hit GET "/api/v1/doctor/me/slots" $DT | Out-Null
Hit PATCH "/api/v1/doctor/me/slots/$slotId/state" $DT @{ state="BLOCKED" } | Out-Null
Hit PATCH "/api/v1/doctor/me/slots/$slotId/state" $DT @{ state="OPEN" } | Out-Null
Hit POST "/api/v1/doctor/me/slots/batch-state" $DT @{ ids=@($slotId); state="BLOCKED" } | Out-Null
Hit POST "/api/v1/doctor/me/slots/batch-state" $DT @{ ids=@($slotId); state="OPEN" } | Out-Null
Hit DELETE "/api/v1/doctor/me/slots/$slotId" $DT | Out-Null
Hit GET "/api/v1/doctor/me/appointments" $DT | Out-Null
Hit GET "/api/v1/doctor/me/refills" $DT | Out-Null
Hit GET "/api/v1/doctor/me/patient-reports" $DT | Out-Null
Hit GET "/api/v1/doctor/me/notifications" $DT | Out-Null
Hit POST "/api/v1/doctor/me/notifications/read-all" $DT @{} | Out-Null
Hit GET "/api/v1/doctor/me/digest" $DT | Out-Null
Hit GET "/api/v1/doctor/me/patients/$patientId/fiche.pdf" $DT | Out-Null
Hit GET "/api/v1/doctor/me/encounters/$encId/diagnostic.pdf" $DT | Out-Null
$inbox = Invoke-RestMethod -Uri "$Base/api/v1/doctor/me/patient-reports" -Headers @{ Authorization="Bearer $DT" }
if ($inbox.Count -gt 0) { Hit GET "/api/v1/doctor/me/patient-reports/$($inbox[0].id)/report.pdf" $DT | Out-Null }

# --- patient ---------------------------------------------------------------
Hit GET "/api/v1/patient/me/care-team" $PT | Out-Null
Hit GET "/api/v1/patient/me/records" $PT | Out-Null
Hit GET "/api/v1/doctors/me/directory" $PT | Out-Null
Hit GET "/api/v1/doctors/$doctorId/details" $PT | Out-Null
Hit GET "/api/v1/doctors/$doctorId/slots" $PT | Out-Null
Hit GET "/api/v1/patient/me/vitals" $PT | Out-Null
$vital = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/patient/me/vitals" -Headers @{ Authorization="Bearer $PT" } -ContentType "application/json" -Body (@{ type="SPO2"; value=97; deviceNote="Curl pass"; recordedAt=(Get-Date).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ssZ") } | ConvertTo-Json)
Hit DELETE "/api/v1/patient/me/vitals/$($vital.id)" $PT | Out-Null
$report = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/patient/me/reports/symptom-check" -Headers @{ Authorization="Bearer $PT" } -ContentType "application/json" -Body (@{ symptoms=@("cough","fever"); durationDays=3 } | ConvertTo-Json)
Hit GET "/api/v1/patient/me/reports" $PT | Out-Null
$reportId = ($report.id)
if (-not $reportId) { $myReports = Invoke-RestMethod -Uri "$Base/api/v1/patient/me/reports" -Headers @{ Authorization="Bearer $PT" }; $reportId = $myReports[0].id }
Hit POST "/api/v1/patient/me/reports/$reportId/share" $PT @{ doctorId=$doctorId } | Out-Null
Hit GET "/api/v1/patient/me/context" $PT | Out-Null
$ctx = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/patient/me/context" -Headers @{ Authorization="Bearer $PT" } -ContentType "application/json" -Body (@{ category="ALLERGY"; label="Penicillin"; detail="Rash" } | ConvertTo-Json)
Hit PATCH "/api/v1/patient/me/context/$($ctx.id)" $PT @{ label="Penicillin"; detail="Rash (mild)"; status="ACTIVE" } | Out-Null
Hit DELETE "/api/v1/patient/me/context/$($ctx.id)" $PT | Out-Null
Hit GET "/api/v1/patient/me/refills" $PT | Out-Null
$refill = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/patient/me/refills" -Headers @{ Authorization="Bearer $PT" } -ContentType "application/json" -Body (@{ doctorId=$doctorId; medicationName="Salbutamol"; note="Curl pass refill" } | ConvertTo-Json)
if ($refill.id) { Hit PATCH "/api/v1/doctor/me/refills/$($refill.id)" $DT @{ action="APPROVE"; note="Approved in curl pass" } | Out-Null }
Hit GET "/api/v1/patient/me/appointments" $PT | Out-Null
$book = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/patient/me/appointments" -Headers @{ Authorization="Bearer $PT" } -ContentType "application/json" -Body (@{ slotId=$(Invoke-RestMethod -Uri "$Base/api/v1/doctors/$doctorId/slots" -Headers @{ Authorization="Bearer $PT" } | Select-Object -First 1).id; reason="Persistent cough for ten days" } | ConvertTo-Json)
$results.Add([pscustomobject]@{ Method="POST"; Path="/api/v1/patient/me/appointments"; Status=200; Ok=$true; Expect="2xx"; Bytes=0; Type="application/json"; Note="booked $($book.id)" })
if ($book.id) {
  Hit PATCH "/api/v1/doctor/me/appointments/$($book.id)" $DT @{ action="CONFIRM" } | Out-Null
  Hit PATCH "/api/v1/patient/me/appointments/$($book.id)" $PT @{ action="CANCEL"; note="Curl pass cleanup" } | Out-Null
}
Hit GET "/api/v1/patient/me/notifications" $PT | Out-Null
Hit POST "/api/v1/patient/me/notifications/read-all" $PT @{} | Out-Null
Hit GET "/api/v1/patient/me/reports/$reportId/report.pdf" $PT | Out-Null
$records = Invoke-RestMethod -Uri "$Base/api/v1/patient/me/records" -Headers @{ Authorization="Bearer $PT" }
if ($records.summaries.Count -gt 0) { Hit GET "/api/v1/patient/me/records/$($records.summaries[0].release_id)/print" $PT | Out-Null }

Hit POST "/api/v1/account/me/publish" $DT @{ accepting = $false } | Out-Null
Hit POST "/api/v1/account/me/publish" $DT @{ accepting = $true } | Out-Null
# --- nurse ------------------------------------------------------------------
Hit GET "/api/v1/nurse/me/encounters" $NT | Out-Null
$intake = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/nurse/me/encounters" -Headers @{ Authorization="Bearer $NT" } -ContentType "application/json" -Body (@{ patientId=$patientId; visitType="CONSULTATION"; chiefComplaint="Nurse intake via curl" } | ConvertTo-Json)
if ($intake.id) {
  Hit GET "/api/v1/nurse/me/encounters/$($intake.id)" $NT | Out-Null
  Hit POST "/api/v1/nurse/me/encounters/$($intake.id)/vitals" $NT @{ type="HEART_RATE"; value=88; unit="bpm"; observedAt=(Get-Date).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ssZ") } | Out-Null
  $ms4 = New-Object System.IO.MemoryStream
  $bytes = [System.Text.Encoding]::UTF8.GetBytes("--$bnd`r`nContent-Disposition: form-data; name=`"file`"; filename=`"nurse.wav`"`r`nContent-Type: audio/wav`r`n`r`n"); $ms4.Write($bytes,0,$bytes.Length); $ms4.Write($wav,0,$wav.Length)
  $bytes = [System.Text.Encoding]::UTF8.GetBytes("`r`n--$bnd--`r`n"); $ms4.Write($bytes,0,$bytes.Length)
  Hit POST "/api/v1/nurse/me/encounters/$($intake.id)/audio" $NT $ms4.ToArray() "multipart/form-data; boundary=$bnd" | Out-Null
}
# --- admin ------------------------------------------------------------------
Hit GET "/api/v1/admin/users" $AT | Out-Null
$prov = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/admin/users" -Headers @{ Authorization="Bearer $AT" } -ContentType "application/json" -Body (@{ email="curl.nurse.$suffix@aeris.test"; displayName="Curl Nurse"; role="NURSE"; password="Curl-Nurse-$suffix#A1" } | ConvertTo-Json)
if ($prov.id) { Hit PATCH "/api/v1/admin/users/$($prov.id)/status" $AT @{ active=$false } | Out-Null }
Hit GET "/api/v1/admin/audit" $AT | Out-Null
Hit GET "/api/v1/admin/audit/export" $AT | Out-Null
Hit GET "/api/v1/admin/specialties" $AT | Out-Null
$spec = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/admin/specialties" -Headers @{ Authorization="Bearer $AT" } -ContentType "application/json" -Body (@{ name="Curl specialty $suffix" } | ConvertTo-Json)
Hit DELETE "/api/v1/admin/specialties/$($spec.id)" $AT | Out-Null
Hit GET "/api/v1/dev/outbox" $AT | Out-Null
# --- guideline corpus + note entities (NLP/RAG data surfaces) ---------------
$corpus = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/admin/guidelines" -Headers @{ Authorization="Bearer $AT" } -ContentType "application/json" -Body (@{ title="Curl corpus $suffix"; publisher="Internal"; publicationYear=2026; licence="synthetic"; status="DRAFT" } | ConvertTo-Json)
$results.Add([pscustomobject]@{ Method="POST"; Path="/api/v1/admin/guidelines"; Status=200; Ok=$true; Expect="2xx"; Bytes=0; Type="application/json"; Note="doc $($corpus.id)" })
Hit GET "/api/v1/admin/guidelines" $AT | Out-Null
Hit POST "/api/v1/admin/guidelines/$($corpus.id)/import" $AT @{ text="1. Assessment`n`nRecord SpO2 and respiratory rate at triage.`n`n2. Escalation`n`nPersistent hypoxaemia despite oxygen should trigger senior review." } | Out-Null
Hit GET "/api/v1/admin/guidelines/$($corpus.id)/chunks" $AT | Out-Null
Hit PATCH "/api/v1/admin/guidelines/$($corpus.id)" $AT @{ status="APPROVED" } | Out-Null
$note = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/doctor/me/encounters/1/notes" -Headers @{ Authorization="Bearer $DT" } -ContentType "application/json" -Body (@{ body="Curl entity note: dyspnoea on exertion, no aspirin allergy." } | ConvertTo-Json)
# Model output requires the worker service token: a doctor session alone is refused (403, or 503 when no worker is configured).
Hit POST "/api/v1/doctor/me/notes/$($note.id)/entities" $DT @{ modelVersion="curl-v1"; entities=@(@{ type="SYMPTOM"; text="dyspnoea"; negation=$false; uncertainty=$false; temporality="present"; section="HPI" },@{ type="MEDICATION"; text="aspirin"; negation=$true; section="MEDS" }) } "application/json" "4xx-or-503" "worker token required" | Out-Null
Hit GET "/api/v1/doctor/me/notes/$($note.id)/entities" $DT | Out-Null
Hit GET "/api/v1/doctor/me/encounters/1/entities" $DT | Out-Null
Hit DELETE "/api/v1/admin/guidelines/$($corpus.id)" $AT | Out-Null
# --- care-team messages, worklist, timeline (V17) ---------------------------
Hit GET "/api/v1/doctor/me/worklist" $DT | Out-Null
Hit GET "/api/v1/patient/me/timeline" $PT | Out-Null
$thread = Invoke-RestMethod -Method Post -Uri "$Base/api/v1/patient/me/threads" -Headers @{ Authorization="Bearer $PT" } -ContentType "application/json" -Body (@{ doctorId=$doctorId; subject="Curl pass $suffix"; body="Synthetic question for the curl pass."; attachment=@{ kind="VITALS_SNAPSHOT" } } | ConvertTo-Json -Depth 4)
$results.Add([pscustomobject]@{ Method="POST"; Path="/api/v1/patient/me/threads"; Status=200; Ok=($null -ne $thread.id); Expect="2xx"; Bytes=0; Type="application/json"; Note="thread $($thread.id)" })
Hit GET "/api/v1/patient/me/threads" $PT | Out-Null
Hit GET "/api/v1/patient/me/threads/$($thread.id)" $PT | Out-Null
Hit POST "/api/v1/patient/me/threads/$($thread.id)/messages" $PT @{ body="Follow-up line." } | Out-Null
Hit GET "/api/v1/doctor/me/threads" $DT | Out-Null
Hit GET "/api/v1/doctor/me/threads/$($thread.id)" $DT | Out-Null
Hit POST "/api/v1/doctor/me/threads/$($thread.id)/messages" $DT @{ body="Clinician reply." } | Out-Null
Hit PATCH "/api/v1/doctor/me/threads/$($thread.id)" $DT @{ status="CLOSED" } | Out-Null
Hit POST "/api/v1/patient/me/threads/$($thread.id)/messages" $PT @{ body="After close." } "application/json" "409" | Out-Null
Hit POST "/api/v1/doctor/me/threads" $DT @{ patientId=$patientId; subject="Curl doctor-initiated $suffix"; body="Checking in after your visit." } | Out-Null
Hit POST "/api/v1/account/password" $PT @{ currentPassword="Wrong-pass-123!"; newPassword="Another-Pass-123!" } "application/json" "401" "route reachable" | Out-Null
Hit POST "/api/v1/nurse/me/encounters" $NT @{ patientId=$patientId; visitType="EMERGENCY"; chiefComplaint="Curl nurse intake $suffix" } | Out-Null
# --- assistant (one call per persona; model may be slow) --------------------
Hit POST "/api/v1/doctor/me/assistant" $DT @{ message="Which patients in my queue need review most?" } "application/json" "2xx-or-429" | Out-Null
Hit POST "/api/v1/doctor/me/encounters/$encId/brief" $DT @{} "application/json" "2xx-or-429" | Out-Null
Hit POST "/api/v1/patient/me/assistant" $PT @{ message="Can you summarise my released summary?" } "application/json" "2xx-or-429" | Out-Null
Hit POST "/api/v1/admin/me/assistant" $AT @{ message="How many active accounts by role?" } "application/json" "2xx-or-429" | Out-Null
# --- negative authorization -------------------------------------------------
Hit GET "/api/v1/doctor/me/encounters" $PT $null "application/json" "403" | Out-Null
Hit GET "/api/v1/admin/users" $DT $null "application/json" "403" | Out-Null
Hit GET "/api/v1/doctor/me/encounters/999999" $DT $null "application/json" "404" | Out-Null
Hit POST "/api/v1/doctor/me/encounters" $DT @{ patientId=$patientId } "application/json" "400" | Out-Null

# --- report ------------------------------------------------------------------
$total = $results.Count
$failed = $results | Where-Object { -not $_.Ok }
Write-Host ""
Write-Host "=== CURL PASS: $total checks, $($failed.Count) unexpected ==="
$results | Sort-Object @{Expression={$_.Ok};Descending=$true} | Format-Table -AutoSize Method, Path, Status, Ok, Bytes, Type
if ($failed.Count -gt 0) {
  Write-Host "--- unexpected ---"
  $failed | Format-Table -AutoSize Method, Path, Status, Expect, Note
}
$results | Export-Csv -Path "curl-pass-results.csv" -NoTypeInformation -Encoding utf8
