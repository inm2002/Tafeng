param(
    [ValidateRange(1024, 65535)][int]$Port = 18769,
    [switch]$NoBrowser,
    [string]$WorkDir = '',
    [switch]$NoPause
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
$OutputEncoding = [Console]::OutputEncoding
$taskRoot = $PSScriptRoot
try {
    $candidates = @(
        (Join-Path $taskRoot '.venv\Scripts\python.exe')
        (Join-Path $taskRoot 'index-runtime\.venv\Scripts\python.exe')
        (Get-Command python -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source)
    )
    $python = $null
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate -PathType Leaf)) {
            & $candidate -c 'import sys; sys.exit(sys.version_info < (3, 11))'
            if ($LASTEXITCODE -eq 0) { $python = $candidate; break }
        }
    }
    if (-not $python) { throw '请安装 Python 3.11 或更高版本，并按使用说明准备工作室环境。' }
    Write-Host '踏风语音工作室正在启动…'
    Write-Host '保持此窗口运行。先试听，满意后再制作完整语音包。'
    Write-Host '关闭窗口会停止当前制作；重新打开可继续已保存的进度。'
    $studioArguments = @('-X', 'utf8', (Join-Path $taskRoot 'studio.py'), '--port', "$Port")
    if ($NoBrowser) { $studioArguments += '--no-browser' }
    if ($WorkDir) { $studioArguments += @('--work-dir', $WorkDir) }
    & $python @studioArguments
    $studioExit = $LASTEXITCODE
    if ($studioExit -ne 0) { throw "制作工具已退出（$studioExit）。项目进度已保留，可重新打开。" }
} catch {
    Write-Host $_.Exception.Message -ForegroundColor Red
    if (-not $NoPause) { Read-Host '按回车关闭窗口' | Out-Null }
    exit 1
}
exit 0
