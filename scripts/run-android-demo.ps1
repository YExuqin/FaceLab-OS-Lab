param([switch]$NoWindow, [string]$CameraImage)
$ErrorActionPreference='Stop'
$NL = [Environment]::NewLine
$deliveryRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
if(-not $deliveryRoot){ $deliveryRoot = (Get-Location).Path }

function Find-Sdk {
    $cands = @()
    if($env:ANDROID_HOME){ $cands += $env:ANDROID_HOME }
    if($env:ANDROID_SDK_ROOT){ $cands += $env:ANDROID_SDK_ROOT }
    $cands += 'C:\Android\Sdk'
    foreach($c in $cands){
        if($c -and (Test-Path -LiteralPath (Join-Path $c 'emulator\emulator.exe'))){ return $c }
    }
    throw '未找到 Android SDK。请安装 SDK，或设置 ANDROID_HOME 指向含 emulator\emulator.exe 的目录。'
}
function First-Existing([string[]]$paths){
    foreach($p in $paths){ if($p -and (Test-Path -LiteralPath $p)){ return $p } }
    return $null
}

$sdk = Find-Sdk
$avdHome = if($env:ANDROID_AVD_HOME){ $env:ANDROID_AVD_HOME } else { 'C:\Android\avd' }
if(Test-Path -LiteralPath $avdHome){ $env:ANDROID_AVD_HOME = $avdHome }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$emu = Join-Path $sdk 'emulator\emulator.exe'

$projectRoot = First-Existing @('C:\FaceLab', (Join-Path $deliveryRoot 'FaceLab'))
$apk = First-Existing @(
    (Join-Path $projectRoot 'app\build\outputs\apk\debug\app-debug.apk'),
    (Join-Path $deliveryRoot 'FaceLab-debug.apk')
)
$fixture = First-Existing @(
    (Join-Path $projectRoot 'app\src\androidTest\assets\fixtures\image_T1.jpg'),
    (Join-Path $deliveryRoot 'FaceLab\app\src\androidTest\assets\fixtures\image_T1.jpg')
)
# 多人演示：-CameraImage <jpg> 可换成合成的多张人脸图
if($CameraImage -and (Test-Path -LiteralPath $CameraImage)){ $fixture = $CameraImage }
if(-not $apk){ throw '未找到 APK：请先构建（gradlew assembleDebug）或保持 FaceLab-debug.apk 与脚本同目录。' }
if(-not $fixture){ throw '未找到摄像头样例 image_T1.jpg。' }

Write-Host ('SDK      : ' + $sdk)
Write-Host ('AVD home : ' + $env:ANDROID_AVD_HOME)
Write-Host ('工程     : ' + $projectRoot)
Write-Host ('APK      : ' + $apk)

$deviceList = (& $adb devices) -join $NL
if($deviceList -match 'emulator-5554\s+device'){
    $avdName = (& $adb -s emulator-5554 emu avd name) -join $NL
    if($avdName -notmatch '^FaceLab_API35'){ throw '5554 端口已被其他模拟器占用，请关闭它或改用其他端口。' }
    & $adb -s emulator-5554 emu kill | Out-Null
    Start-Sleep -Seconds 3
}

$logDir = Join-Path $env:TEMP 'FaceLab-emulator'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$cameraFixture = Join-Path $logDir 'camera.jpg'
Copy-Item -LiteralPath $fixture -Destination $cameraFixture -Force
if((Get-FileHash -LiteralPath $fixture -Algorithm SHA256).Hash -ne (Get-FileHash -LiteralPath $cameraFixture -Algorithm SHA256).Hash){ throw '样例复制校验失败' }

$arguments = @('-avd','FaceLab_API35','-no-audio','-no-snapshot','-no-boot-anim','-gpu','swiftshader','-memory','4096','-cores','4','-port','5554','-camera-front',('"imagefile:' + $cameraFixture.Replace('\','/') + '"'),'-camera-back','none')
if($NoWindow){ $arguments += '-no-window' }
$windowStyle = if($NoWindow){ 'Hidden' } else { 'Normal' }
Start-Process -FilePath $emu -ArgumentList $arguments -WindowStyle $windowStyle -RedirectStandardOutput (Join-Path $logDir 'stdout.log') -RedirectStandardError (Join-Path $logDir 'stderr.log') | Out-Null

$deadline = (Get-Date).AddSeconds(240)
do {
    Start-Sleep -Seconds 2
    try { $boot = (& $adb -s emulator-5554 shell getprop sys.boot_completed 2>$null) -join '' } catch { $boot = '' }
    if((Get-Date) -gt $deadline){ throw ('模拟器未在 240 秒内启动，日志：' + $logDir) }
} while($boot.Trim() -ne '1')

& $adb -s emulator-5554 install -r $apk
if($LASTEXITCODE -ne 0){ throw 'APK 安装失败' }
# 首次安装后运行时权限是未授予状态，模拟器演示前直接授予相机权限
& $adb -s emulator-5554 shell pm grant edu.swu.facelab android.permission.CAMERA 2>$null
# 登录页是唯一入口；调试包支持 admin_auto 免键盘自动登录，便于自动化演示
& $adb -s emulator-5554 shell am start -W -n edu.swu.facelab/.ui.LoginActivity --ez admin_auto true | Out-Null

$appPid = ((& $adb -s emulator-5554 shell pidof edu.swu.facelab) -join '').Trim()
$faceSeen = $false
for($attempt = 0; $attempt -lt 20; $attempt++){
    Start-Sleep -Seconds 1
    $recent = (& $adb -s emulator-5554 logcat -d -t 200 ('--pid=' + $appPid) -s 'FaceLab:I' '*:S') -join $NL
    if($recent -match '"event":"prediction"[^\r\n]*"face_count":[1-9]'){ $faceSeen = $true; break }
}
if(-not $faceSeen){ throw ('App 已打开，但样例前摄尚未产生人脸结果。日志目录：' + $logDir) }
Write-Host 'FaceLab 已启动：前摄使用公开样例回放，可直接操作界面。'
