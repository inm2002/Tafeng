<#
.SYNOPSIS
Runs the opt-in Kotlin + Google Bumble virtual BLE integration test.
.EXAMPLE
# If Bumble 0.0.226 and its dependencies are not installed, from the project root:
python -m pip install --index-url https://pypi.tuna.tsinghua.edu.cn/simple --target .\build\qa-ble\site-packages bumble==0.0.226
.\tools\ble\run.ps1
#>
param([string]$Python = 'python')

$ErrorActionPreference = 'Stop'
$project = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$cache = Join-Path $project 'build\qa-ble'
$wheel = Join-Path $cache 'bumble-0.0.226-py3-none-any.whl'
$localLibs = Join-Path $cache 'site-packages'
$pythonCommand = (Get-Command -Name $Python -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
$keys = 'PYTHONPATH', 'ROAD_BLE_HCI', 'ROAD_BLE_SCRIPT', 'ROAD_BLE_PYTHON', 'PYTHONDONTWRITEBYTECODE'
$before = @{}
foreach ($key in $keys) { $before[$key] = [Environment]::GetEnvironmentVariable($key, 'Process') }

try {
    $paths = @()
    if (Test-Path -LiteralPath $wheel) {
        $expected = '1438c1713e7652bf42d794ee7e70e37af01ab7b5ffe1559e28c1faed9f2c5ca7'
        if ((Get-FileHash -LiteralPath $wheel -Algorithm SHA256).Hash -ne $expected) {
            throw 'The Bumble wheel checksum differs from the PyPI 0.0.226 release.'
        }
        $paths += $wheel
    }
    if (Test-Path -LiteralPath $localLibs) { $paths += $localLibs }
    if ($env:PYTHONPATH) { $paths += $env:PYTHONPATH }
    $env:PYTHONPATH = $paths -join [IO.Path]::PathSeparator
    $env:PYTHONDONTWRITEBYTECODE = '1'
    & $pythonCommand -c "from importlib.metadata import version; from bumble.controller import Controller; assert version('bumble') == '0.0.226'"
    if ($LASTEXITCODE -ne 0) { throw 'Install Google Bumble 0.0.226 for the selected Python. See Get-Help .\tools\ble\run.ps1 -Examples.' }

    $env:ROAD_BLE_HCI = '1'
    $env:ROAD_BLE_PYTHON = $pythonCommand
    $env:ROAD_BLE_SCRIPT = Join-Path $PSScriptRoot 'virtual_pair.py'
    & (Join-Path $project 'gradlew.bat') -p $project ':app:testDebugUnitTest' --tests 'cn.roadmeter.BumbleGattTest' --rerun
    if ($LASTEXITCODE -ne 0) { throw "BLE integration test failed (Gradle exit $LASTEXITCODE)." }
} finally {
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $before[$key], 'Process') }
}
