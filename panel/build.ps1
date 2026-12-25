# 重新编译 MMDVM 控制台（WinForms / .NET Framework 4.8）
# v1.12 起把 MMDVMHost.exe 和默认 MMDVM.ini 内嵌进 exe，产物是单文件
$ErrorActionPreference = "Stop"
$csc = "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\MSBuild\Current\Bin\Roslyn\csc.exe"
if (-not (Test-Path $csc)) { $csc = "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe" }
$fw  = "C:\Windows\Microsoft.NET\Framework64\v4.0.30319"
$src = Split-Path -Parent $MyInvocation.MyCommand.Path

# 内嵌资源：主机程序取上级目录里的 MMDVMHost.exe，配置模板取同目录下的 MMDVM.ini.template
$hostExe = Join-Path (Split-Path -Parent $src) "MMDVMHost.exe"
if (-not (Test-Path $hostExe)) { $hostExe = Join-Path (Split-Path -Parent $src) "bin\MMDVMHost.exe" }
$iniTpl  = Join-Path $src "MMDVM.ini.template"

$args = @(
  "/nologo", "/target:winexe", "/platform:anycpu", "/optimize+", "/nostdlib+",
  "/r:$fw\mscorlib.dll", "/r:$fw\System.dll", "/r:$fw\System.Core.dll",
  "/r:$fw\System.Drawing.dll", "/r:$fw\System.Windows.Forms.dll",
  "/resource:$hostExe,MMDVMHost.exe",
  "/out:$src\MMDVMPanel.exe", "$src\Panel.cs"
)
if (Test-Path $iniTpl) { $args = @("/resource:$iniTpl,MMDVM.ini") + $args }

# 赞赏码（关于页「支持本项目」用，内嵌后仍是单文件）
$qr = Join-Path $src "qr_donate.png"
if (Test-Path $qr) { $args = @("/resource:$qr,qr_donate.png") + $args }

& $csc @args
if ($LASTEXITCODE -ne 0) { throw "编译失败" }

Write-Host ""
Write-Host ("产物: " + (Join-Path $src "MMDVMPanel.exe"))
Write-Host ("大小: " + (Get-Item (Join-Path $src "MMDVMPanel.exe")).Length + " 字节（含内嵌主机）")