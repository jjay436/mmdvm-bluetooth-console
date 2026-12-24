# 构建 MMDVM 手机主机 APK
# 依赖：Android SDK (build-tools 34 / platform 34)、NDK r26d、JDK 17
$ErrorActionPreference = "Stop"

$root   = "C:\AndroidDev\mmdvmphone"
$sdk    = "C:\AndroidDev\sdk"
$ndk    = "C:\AndroidDev\ndk\android-ndk-r26d"
$bt     = Join-Path $sdk "build-tools\34.0.0"
$jar    = Join-Path $sdk "platforms\android-34\android.jar"
$jdk    = "C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot"
$srcdir = "C:\Users\jjay1\Desktop\MMDVM-版本分离\修改版-蓝牙+面板\source\MMDVM-Host-20200630"

# 版本号只在这里改：manifest / aapt2 / BuildConfig 三处都从这里取
$VERSION_CODE = 24
$VERSION_NAME = "1.24"

$toolchain = Join-Path $ndk "toolchains\llvm\prebuilt\windows-x86_64"
$tcbin     = Join-Path $toolchain "bin"
$sysroot   = Join-Path $toolchain "sysroot"
$clang     = Join-Path $tcbin "clang.exe"
$clangxx   = Join-Path $tcbin "clang++.exe"
$target    = "aarch64-linux-android24"

$env:JAVA_HOME = $jdk
$env:PATH = "$jdk\bin;$bt;$env:SystemRoot\System32;$env:SystemRoot;" + $env:PATH

$libdir = Join-Path $root "libs\arm64-v8a"
$objdir = Join-Path $root "obj"
$dexdir = Join-Path $root "dex"
foreach ($d in @($objdir, $dexdir)) {
    if (Test-Path $d) { Remove-Item $d -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $d | Out-Null
}
New-Item -ItemType Directory -Force -Path $libdir | Out-Null

# ---------- 1. 原生库 ptymux ----------
Write-Host "[1/5] 编译 ptymux.so"
& $clang --target=$target --sysroot=$sysroot -O2 -fPIC -shared `
    (Join-Path $root "jni\ptymux.c") -o (Join-Path $libdir "libptymux.so") -llog
if ($LASTEXITCODE -ne 0) { throw "ptymux 编译失败" }

# ---------- 2. MMDVMHost ----------
$hostOut = Join-Path $libdir "libmmdvmhost.so"
$prebuilt = Join-Path $root "libmmdvmhost.so"
if (Test-Path $prebuilt) {
    Write-Host "[2/5] 复用已交叉编译好的 MMDVMHost"
    Copy-Item $prebuilt $hostOut -Force
} else {
    Write-Host "[2/5] 交叉编译 MMDVMHost（96 个源文件，耐心等）"
    $skip = @('HD44780', 'OLED', 'RemoteCommand')   # 树莓派 OLED/HD44780 驱动，安卓上不需要
    $cpps = Get-ChildItem $srcdir -Filter *.cpp | Where-Object { $skip -notcontains $_.BaseName } | ForEach-Object { $_.FullName }
    $common = @("--target=$target", "--sysroot=$sysroot", "-std=c++11", "-O2", "-fPIE", "-pie",
                "-static-libstdc++", "-Wno-everything", "-I$srcdir")
    & $clangxx @common @cpps -o $hostOut -llog -lm
    if ($LASTEXITCODE -ne 0) { throw "MMDVMHost 编译失败（看上面第一条 error）" }
}
Write-Host ("    产物大小: {0} MB" -f [math]::Round((Get-Item $hostOut).Length / 1MB, 2))

# ---------- 3. 资源打包 ----------
Write-Host "[3/5] aapt2 打包资源与清单"
$baseApk = Join-Path $root "base.apk"
if (Test-Path $baseApk) { Remove-Item $baseApk -Force }
& (Join-Path $bt "aapt2.exe") link -o $baseApk -I $jar `
    --manifest (Join-Path $root "AndroidManifest.xml") `
    -A (Join-Path $root "assets") `
    --min-sdk-version 24 --target-sdk-version 34 `
    --version-code $VERSION_CODE --version-name $VERSION_NAME
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

# ---------- 4. Java 编译 ----------
Write-Host "[4/5] 编译 Java 与 dex"
# BuildConfig：AprsUploader 的登录串读 VERSION_NAME，避免版本号又散落一处
$bcDir = Join-Path $root "gen\com\bd7msl\mmdvmphone"
New-Item -ItemType Directory -Force -Path $bcDir | Out-Null
$bcSrc = @"
package com.bd7msl.mmdvmphone;
public final class BuildConfig {
    public static final int VERSION_CODE = $VERSION_CODE;
    public static final String VERSION_NAME = "$VERSION_NAME";
}
"@
# 必须无 BOM：Windows PowerShell 5.1 的 -Encoding UTF8 会写 UTF-8 BOM，
# javac -encoding UTF-8 见到 BOM 直接报 illegal character '\ufeff'
[IO.File]::WriteAllText((Join-Path $bcDir "BuildConfig.java"), $bcSrc,
    (New-Object System.Text.UTF8Encoding($false)))
$javas = Get-ChildItem (Join-Path $root "src") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$javas += (Join-Path $bcDir "BuildConfig.java")
& (Join-Path $jdk "bin\javac.exe") -encoding UTF-8 -source 8 -target 8 -nowarn `
    -classpath $jar -d $objdir @javas
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

$classes = Get-ChildItem $objdir -Recurse -Filter *.class | ForEach-Object { $_.FullName }
& (Join-Path $bt "d8.bat") --lib $jar --min-api 24 --output $dexdir @classes
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

# ---------- 5. 组装、对齐、签名 ----------
Write-Host "[5/5] 组装 APK 并签名"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($baseApk, "Update")
function Add-File($zip, $entryName, $path) {
    $e = $zip.GetEntry($entryName)
    if ($e) { $e.Delete() }
    $entry = $zip.CreateEntry($entryName, [System.IO.Compression.CompressionLevel]::Optimal)
    $s = $entry.Open()
    $fs = [System.IO.File]::OpenRead($path)
    $fs.CopyTo($s)
    $fs.Close(); $s.Close()
}
Add-File $zip "classes.dex" (Join-Path $dexdir "classes.dex")
Add-File $zip "lib/arm64-v8a/libptymux.so" (Join-Path $libdir "libptymux.so")
Add-File $zip "lib/arm64-v8a/libmmdvmhost.so" (Join-Path $libdir "libmmdvmhost.so")
$zip.Dispose()

$aligned = Join-Path $root "aligned.apk"
$finalApk = Join-Path $root "MMDVM手机主机.apk"
$ks = "C:\AndroidDev\app\mmdvm-bridge.keystore"
if (Test-Path $aligned) { Remove-Item $aligned -Force }
if (Test-Path $finalApk) { Remove-Item $finalApk -Force }

& (Join-Path $bt "zipalign.exe") -f -p 4 $baseApk $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

& (Join-Path $bt "apksigner.bat") sign --ks $ks --ks-pass "pass:mmdvm123" `
    --ks-key-alias mmdvm --key-pass "pass:mmdvm123" --out $finalApk $aligned
if ($LASTEXITCODE -ne 0) { throw "签名失败" }

& (Join-Path $bt "apksigner.bat") verify --verbose $finalApk

Write-Host ""
Write-Host ("完成: " + $finalApk + "  " + [math]::Round((Get-Item $finalApk).Length / 1KB) + " KB")