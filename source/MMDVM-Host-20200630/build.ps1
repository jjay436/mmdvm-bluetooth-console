# 重新编译 MMDVMHost（Release x64）
# 用法：在本目录执行 .\build.ps1
$ErrorActionPreference = "Stop"
$msbuild = "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\MSBuild\Current\Bin\MSBuild.exe"
$src = Split-Path -Parent $MyInvocation.MyCommand.Path

if (-not (Test-Path (Join-Path $src "GitVersion.h"))) {
    'const char *gitversion = "d0fa27bfd1d5331a06fc71d0f67369eb97baac95";' |
        Set-Content -Path (Join-Path $src "GitVersion.h") -Encoding ascii
}

& $msbuild (Join-Path $src "MMDVMHost.vcxproj") /p:Configuration=Release /p:Platform=x64 /p:PlatformToolset=v143 /p:PreBuildEvent= /m /nologo /v:m

Write-Host ""
Write-Host ("产物: " + (Join-Path $src "x64\Release\MMDVMHost.exe"))