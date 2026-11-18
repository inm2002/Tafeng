param(
    [string[]]$Tasks = @(':app:assembleDebug', ':app:testDebugUnitTest', ':app:lintDebug'),
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
$projectPath = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$candidates = @($env:JAVA_HOME)
foreach ($vendor in 'Eclipse Adoptium','Java','Microsoft') {
    $candidates += @(Get-ChildItem (Join-Path $env:ProgramFiles $vendor) -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue | Sort-Object Name -Descending | ForEach-Object FullName)
}
$jdkPath = $candidates | Where-Object {
    $_ -and (Test-Path -LiteralPath (Join-Path $_ 'bin\javac.exe')) -and
        (Select-String -LiteralPath (Join-Path $_ 'release') -Pattern '^JAVA_VERSION="17[."]' -Quiet -ErrorAction SilentlyContinue)
} | Select-Object -First 1
if (-not $jdkPath) { throw 'JDK 17 is required. Set JAVA_HOME to an installed JDK 17.' }
$previousJava = $env:JAVA_HOME
try {
    $env:JAVA_HOME = $jdkPath
    Push-Location -LiteralPath $projectPath
    $wrapperArgs = @('-Dfile.encoding=UTF-8', '-classpath', (Join-Path $projectPath 'gradle\wrapper\gradle-wrapper.jar'), 'org.gradle.wrapper.GradleWrapperMain') + $Tasks
    if ($Offline) { $wrapperArgs += '--offline' }
    # Direct invocation preserves Unicode paths independently of cmd.exe's code page.
    & (Join-Path $jdkPath 'bin\java.exe') @wrapperArgs
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
    $env:JAVA_HOME = $previousJava
}
