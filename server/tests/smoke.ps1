$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$runDir = Join-Path $project ('obj/smoke-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $runDir | Out-Null
$assembly = Join-Path $project 'bin/Debug/net10.0/MotionCam.Server.dll'
$oldUser = $env:MOTIONCAM_ADMIN_USER; $oldPassword = $env:MOTIONCAM_ADMIN_PASSWORD
$env:MOTIONCAM_ADMIN_USER = 'rootadmin'; $env:MOTIONCAM_ADMIN_PASSWORD = 'test-password-12345'
$process = $null
try {
    $process = Start-Process -FilePath 'dotnet' -ArgumentList @($assembly, '--contentRoot', $runDir, '--urls', 'http://127.0.0.1:5099') -PassThru -WindowStyle Hidden -RedirectStandardOutput (Join-Path $runDir 'out.log') -RedirectStandardError (Join-Path $runDir 'error.log')
    $base = 'http://127.0.0.1:5099'
    for ($i=0; $i -lt 50; $i++) { try { Invoke-WebRequest "$base/api/csrf" -UseBasicParsing | Out-Null; break } catch { Start-Sleep -Milliseconds 200 } }
    function Session { New-Object Microsoft.PowerShell.Commands.WebRequestSession }
    function Csrf($session) { (Invoke-RestMethod "$base/api/csrf" -WebSession $session).token }
    function Post($path, $session, $csrf, $data) { Invoke-RestMethod "$base$path" -Method Post -WebSession $session -Headers @{ 'X-CSRF-TOKEN'=$csrf } -ContentType 'application/json' -Body ($data | ConvertTo-Json -Compress) }
    function ExpectStatus([int]$status, [scriptblock]$action) {
        try { & $action | Out-Null; throw "Expected HTTP $status" } catch { if ($_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq $status) { return }; throw }
    }
    $admin=Session; $ac=Csrf $admin; Post '/api/login' $admin $ac @{username='rootadmin';password='test-password-12345'} | Out-Null; $ac=Csrf $admin
    $anon=Session; $anonCsrf=Csrf $anon
    ExpectStatus 401 { Post '/api/admin/users' $anon $anonCsrf @{username='intruder';password='password-12345'} }
    ExpectStatus 404 { Post '/api/register' $anon $anonCsrf @{username='intruder';password='password-12345'} }
    Post '/api/admin/users' $admin $ac @{username='alice';password='alice-password-123'} | Out-Null
    Post '/api/admin/users' $admin $ac @{username='bob';password='bob-password-12345'} | Out-Null
    if (!(Invoke-RestMethod "$base/api/me" -WebSession $admin).admin) { throw 'Creating user replaced admin session' }
    $a=Session; $csrfA=Csrf $a; Post '/api/login' $a $csrfA @{username='alice';password='alice-password-123'} | Out-Null; $csrfA=Csrf $a
    ExpectStatus 403 { Post '/api/admin/users' $a $csrfA @{username='intruder';password='password-12345'} }
    ExpectStatus 400 { Post '/api/cameras' $a $csrfA @{name='invalid';serverUrl='javascript:alert(1)'} }
    $cam=Post '/api/cameras' $a $csrfA @{name='Alice camera';serverUrl='https://camera.example.com:8444'}
    if (!$cam.qrSvg.Contains('<svg') -or $cam.serverUrl -ne 'https://camera.example.com:8444') { throw 'Pairing QR missing' }
    $qr=Post '/api/cameras/qr' $a $csrfA @{name='Alice camera';token=$cam.token;serverUrl='https://other.example.com'}
    if (!$qr.qrSvg.Contains('<svg')) { throw 'QR rebuild failed' }
    if ($cam.token.Length -ne 64) { throw 'Invalid pairing token' }
    $b=Session; $csrfB=Csrf $b; Post '/api/login' $b $csrfB @{username='bob';password='bob-password-12345'} | Out-Null; $csrfB=Csrf $b
    ExpectStatus 404 { Post '/api/cameras/qr' $b $csrfB @{name='Alice camera';token=$cam.token;serverUrl='https://other.example.com'} }
    $otherCameras = Invoke-RestMethod "$base/api/cameras" -WebSession $b
    if ($null -ne $otherCameras -and @($otherCameras).Count -ne 0) { throw 'Camera ownership leak' }
    ExpectStatus 404 { Invoke-WebRequest "$base/api/cameras/$($cam.id)/frame" -WebSession $b -UseBasicParsing }
    $device=@{Authorization="Bearer $($cam.token)"}
    $motionId=[guid]::NewGuid().ToString()
    Invoke-RestMethod "$base/api/device/poll?motion=$motionId" -Headers $device | Out-Null
    if ((Invoke-RestMethod "$base/api/cameras" -WebSession $a)[0].motion -ne $motionId) { throw 'Motion event missing from owner dashboard' }
    Post '/api/admin/quota' $admin $ac @{mib=1} | Out-Null
    ExpectStatus 403 { Post '/api/admin/quota' $a $csrfA @{mib=2} }
    $clipName='motion_123_456.mp4'
    $clipPath="/api/cameras/$($cam.id)/clips/$clipName"
    $sample=[byte[]](0,0,0,12,102,116,121,112,0,0,0,0)
    Invoke-WebRequest "$base/api/device/clips/$clipName" -Method Post -Headers $device -ContentType 'video/mp4' -Body $sample -UseBasicParsing | Out-Null
    ExpectStatus 404 { Post "$clipPath/delete" $b $csrfB @{} }
    if ((Invoke-WebRequest "$base$clipPath" -WebSession $a -UseBasicParsing).RawContentLength -ne 12) {throw 'Clip read failed'}
    Post "$clipPath/delete" $a $csrfA @{} | Out-Null
    ExpectStatus 404 { Invoke-WebRequest "$base$clipPath" -WebSession $a -UseBasicParsing }
    $poll=Invoke-RestMethod "$base/api/device/poll?allow=0&threshold=80&tail=10&ack=0" -Headers $device
    if ($poll.name -ne 'Alice camera') { throw 'Server camera name not delivered' }
    Post "/api/cameras/$($cam.id)/rename" $a $csrfA @{name='Renamed camera'} | Out-Null
    $poll=Invoke-RestMethod "$base/api/device/poll?allow=0&threshold=80&tail=10&ack=0" -Headers $device
    if ($poll.name -ne 'Renamed camera') { throw 'Server rename not delivered' }
    if ($poll.watching) { throw 'Image requested without viewer' }
    ExpectStatus 409 { Post "/api/cameras/$($cam.id)/settings" $a $csrfA @{threshold=1;tailSeconds=30} }
    $null=Invoke-WebRequest "$base/api/cameras/$($cam.id)/frame" -WebSession $a -UseBasicParsing
    $poll=Invoke-RestMethod "$base/api/device/poll?allow=1&threshold=80&tail=10&ack=0" -Headers $device
    if (!$poll.watching) { throw 'Viewer not detected' }
    $jpeg=[byte[]](255,216,255,217)
    $null=Invoke-WebRequest "$base/api/device/frame" -Method Post -Headers $device -ContentType 'image/jpeg' -Body $jpeg -UseBasicParsing
    $frame=Invoke-WebRequest "$base/api/cameras/$($cam.id)/frame" -WebSession $a -UseBasicParsing
    if ($frame.StatusCode -ne 200 -or $frame.RawContentLength -ne 4) { throw 'Frame delivery failed' }
    Post "/api/cameras/$($cam.id)/settings" $a $csrfA @{threshold=1;tailSeconds=30} | Out-Null
    $poll=Invoke-RestMethod "$base/api/device/poll?allow=1&threshold=80&tail=10&ack=0" -Headers $device
    if ($poll.threshold -ne 1 -or $poll.tailSeconds -ne 30) { throw 'Remote settings delivery failed' }
    $null=Invoke-RestMethod "$base/api/device/poll?allow=0&threshold=80&tail=10&ack=0" -Headers $device
    $poll=Invoke-RestMethod "$base/api/device/poll?allow=1&threshold=80&tail=10&ack=0" -Headers $device
    if ($null -ne $poll.threshold) { throw 'Revoked setting remained queued' }
    Post "/api/cameras/$($cam.id)/settings" $a $csrfA @{threshold=2;tailSeconds=40} | Out-Null
    $poll=Invoke-RestMethod "$base/api/device/poll?allow=1&threshold=80&tail=10&ack=0&epoch=2" -Headers $device
    if ($null -ne $poll.threshold) { throw 'Settings survived a consent change' }
    $users=Invoke-RestMethod "$base/api/admin/users" -WebSession $admin
    if ($users.Count -ne 3) { throw 'Administrator user listing failed' }
    ExpectStatus 404 { Invoke-WebRequest "$base/api/cameras/$($cam.id)/frame" -WebSession $admin -UseBasicParsing }
    ExpectStatus 403 { Invoke-WebRequest "$base/api/admin/users" -WebSession $a -UseBasicParsing }
    ExpectStatus 404 { Post "/api/cameras/$($cam.id)/rotate" $b $csrfB @{} }
    $bob=$users | Where-Object username -eq 'bob'; Post "/api/admin/users/$($bob.id)/status" $admin $ac @{disabled=$true} | Out-Null
    ExpectStatus 401 { Invoke-WebRequest "$base/api/cameras" -WebSession $b -UseBasicParsing }
    ExpectStatus 400 { Post "/api/cameras/$($cam.id)/rotate" $a $csrfA @{serverUrl='http://example.com'} }
    $null=Invoke-RestMethod "$base/api/device/poll?allow=0" -Headers $device
    $newToken=Post "/api/cameras/$($cam.id)/rotate" $a $csrfA @{serverUrl='https://camera.example.com:8444'}
    if (!$newToken.qrSvg.Contains('<svg') -or $newToken.name -ne 'Renamed camera') { throw 'Rotated QR missing' }
    ExpectStatus 401 { Invoke-WebRequest "$base/api/device/poll?allow=0" -Headers $device -UseBasicParsing }
    $device=@{Authorization="Bearer $($newToken.token)"}
    $null=Invoke-RestMethod "$base/api/device/poll?allow=0&threshold=80&tail=10&ack=0" -Headers $device
    Post "/api/cameras/$($cam.id)/delete" $a $csrfA @{} | Out-Null
    ExpectStatus 401 { Invoke-WebRequest "$base/api/device/poll?allow=0" -Headers $device -UseBasicParsing }
    Write-Output 'Server integration checks passed: ownership, admin, consent, pairing and on-demand frames.'
} finally {
    if ($process -and !$process.HasExited) { Stop-Process -Id $process.Id }
    $env:MOTIONCAM_ADMIN_USER=$oldUser; $env:MOTIONCAM_ADMIN_PASSWORD=$oldPassword
}
