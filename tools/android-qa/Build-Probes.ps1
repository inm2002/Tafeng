param(
    [string]$AndroidSdk = $env:ANDROID_HOME,
    [string]$Jdk = $env:JAVA_HOME,
    [string]$KeyStore = (Join-Path $env:USERPROFILE '.android\debug.keystore')
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..')).Path
if (!$AndroidSdk -or !$Jdk) { throw 'Supply -AndroidSdk and -Jdk, or set ANDROID_HOME and JAVA_HOME.' }
$classes = Join-Path $root 'app\build\intermediates\runtime_app_classes_jar\preview\bundlePreviewClassesToRuntimeJar\classes.jar'
$target = Join-Path $root 'app\build\outputs\apk\preview\app-preview.apk'
$android = Join-Path $AndroidSdk 'platforms\android-35\android.jar'
$tools = Join-Path $AndroidSdk 'build-tools\35.0.0'
$java = Join-Path $Jdk 'bin\java.exe'
$javac = Join-Path $Jdk 'bin\javac.exe'
$aapt = Join-Path $tools 'aapt.exe'
$d8 = Join-Path $tools 'lib\d8.jar'
$signer = Join-Path $tools 'lib\apksigner.jar'
$aligner = Join-Path $tools 'zipalign.exe'
$gradleHome = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { Join-Path $env:USERPROFILE '.gradle' }
$stdlib = Get-ChildItem -Path "$gradleHome\caches\modules-2\files-2.1\org.jetbrains.kotlin\kotlin-stdlib\1.9.24\*\kotlin-stdlib-1.9.24.jar" | Select-Object -First 1 -ExpandProperty FullName
foreach ($path in $classes,$target,$android,$java,$javac,$aapt,$d8,$signer,$aligner,$KeyStore,$stdlib) {
    if (!(Test-Path -LiteralPath $path -PathType Leaf)) { throw "Missing required input $path" }
}
function Get-CertDigest([string]$apk) {
    $result = & $java -jar $signer verify --print-certs $apk
    if ($LASTEXITCODE -ne 0) {throw "APK verification failed for $apk"}
    $cert = ($result | Select-String '^Signer #1 certificate SHA-256 digest: ' | Select-Object -First 1).Line
    if (!$cert) {throw "No signing certificate in $apk"}
    return $cert
}
$package = & $aapt dump badging $target | Select-String "^package: name='cn.roadmeter.preview' "
if (!$package) {throw 'Expected the preview build of the app'}
$cert = Get-CertDigest $target
$out = Join-Path $root 'build\android-qa'
$probes = @(
    @{ Name='Soak'; Dir='device'; Entry='LongRideProbe'; MinApi=26 }
    @{ Name='Renderer'; Dir='renderer'; Entry='RendererProbe'; MinApi=26 }
    @{ Name='GpsWatch'; Dir='gpswatch'; Entry='Passive'; MinApi=33 }
    @{ Name='Intent'; Dir='intent'; Entry='IntentProbe'; MinApi=26 }
)
foreach ($probe in $probes) {
    $src = Join-Path $PSScriptRoot $probe.Dir
    $source = Join-Path $src ($probe.Entry + '.java')
    $manifest = Join-Path $src 'AndroidManifest.xml'
    $build = Join-Path $out ('out-' + [guid]::NewGuid().ToString('N').Substring(0,8))
    $apk = Join-Path $out ("Tafeng-Preview-" + $probe.Name + ".apk")
    [void][IO.Directory]::CreateDirectory((Join-Path $build 'classes'))
    Push-Location -LiteralPath $build
    try {
        & $javac -encoding UTF-8 --release 8 -proc:none -cp "$android;$classes;$stdlib" -d classes $source
        if ($LASTEXITCODE) {throw 'javac failed'}
        $compiled = Get-ChildItem -LiteralPath classes -Filter '*.class' -Recurse | Select-Object -ExpandProperty FullName
        & $java -cp $d8 com.android.tools.r8.D8 --debug --min-api $probe.MinApi --lib $android --classpath $classes --classpath $stdlib --output . $compiled
        if ($LASTEXITCODE) {throw 'D8 failed'}
        & $aapt package -M $manifest -I $android -F unsigned.apk
        if ($LASTEXITCODE) {throw 'aapt package failed'}
        & $aapt add unsigned.apk classes.dex
        if ($LASTEXITCODE) {throw 'aapt add failed'}
        & $aligner 4 unsigned.apk aligned.apk
        if ($LASTEXITCODE) {throw 'zipalign failed'}
        & $java -jar $signer sign --ks $KeyStore --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey --out probe.apk aligned.apk
        if ($LASTEXITCODE) {throw 'debug signing failed'}
        if ((Get-CertDigest 'probe.apk') -ne $cert) {throw 'The probe and app must have identical debug certificates'}
        Copy-Item -LiteralPath 'probe.apk' -Destination $apk
        "$package"
        $cert
        Get-FileHash -LiteralPath $apk | Format-List
    } finally {Pop-Location}
}
