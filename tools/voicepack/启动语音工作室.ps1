# Compatibility entry point. The implementation is UTF-8 with BOM for Windows PowerShell 5.
& (Join-Path $PSScriptRoot 'start-voice-studio.ps1') @args
exit $LASTEXITCODE
