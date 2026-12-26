param(
    [string]$AndroidSdk = $env:ANDROID_HOME,
    [string]$Jdk = $env:JAVA_HOME,
    [string]$KeyStore = (Join-Path $env:USERPROFILE '.android\debug.keystore')
)
$ErrorActionPreference = 'Stop'
$android = Join-Path $AndroidSdk 'platforms\android-35\android.jar'
$tools = Join-Path $AndroidSdk 'build-tools\35.0.0'
$java = Join-Path $Jdk 'bin\java.exe'
$javac = Join-Path $Jdk 'bin\javac.exe'
$aapt = Join-Path $tools 'aapt.exe'
$d8 = Join-Path $tools 'lib\d8.jar'
$signer = Join-Path $tools 'lib\apksigner.jar'
$aligner = Join-Path $tools 'zipalign.exe'
$manifest = Join-Path $PSScriptRoot 'AndroidManifest.xml'
$src = Join-Path $PSScriptRoot 'HeadingProbe.java'
foreach ($p in $android,$java,$javac,$aapt,$d8,$signer,$aligner,$KeyStore,$manifest,$src) {
    if (!(Test-Path -LiteralPath $p -PathType Leaf)) { throw "Missing $p" }
}
$build = Join-Path $PSScriptRoot ('out-' + [guid]::NewGuid().ToString('N').Substring(0,8))
$apk = Join-Path $PSScriptRoot 'HeadingLab.apk'
[void][IO.Directory]::CreateDirectory((Join-Path $build 'classes'))
Push-Location -LiteralPath $build
try {
    & $javac -encoding UTF-8 --release 8 -proc:none -cp $android -d classes $src
    if ($LASTEXITCODE) {throw 'javac failed'}
    $compiled = Get-ChildItem -LiteralPath classes -Filter '*.class' -Recurse | Select-Object -ExpandProperty FullName
    & $java -cp $d8 com.android.tools.r8.D8 --debug --min-api 33 --lib $android --output . $compiled
    if ($LASTEXITCODE) {throw 'D8 failed'}
    & $aapt package -M $manifest -I $android -F unsigned.apk
    if ($LASTEXITCODE) {throw 'aapt package failed'}
    & $aapt add unsigned.apk classes.dex
    if ($LASTEXITCODE) {throw 'aapt add failed'}
    & $aligner 4 unsigned.apk aligned.apk
    if ($LASTEXITCODE) {throw 'zipalign failed'}
    & $java -jar $signer sign --ks $KeyStore --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey --out signed.apk aligned.apk
    if ($LASTEXITCODE) {throw 'debug signing failed'}
    & $java -jar $signer verify --print-certs signed.apk
    if ($LASTEXITCODE) {throw 'signature verification failed'}
    $package = & $aapt dump badging signed.apk | Select-String "^package: name='cn.roadmeter.preview.headinglab' "
    if (!$package) {throw 'Unexpected package'}
    Copy-Item -LiteralPath 'signed.apk' -Destination $apk
    "$package"
    Get-FileHash -LiteralPath $apk | Format-List
} finally { Pop-Location }
