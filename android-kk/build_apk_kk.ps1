# Android 4.4（API19）分支构建脚本：aapt2 + javac + d8 + apksigner，无需 Gradle
# 用法: powershell -ExecutionPolicy Bypass -File build_apk_kk.ps1
$ErrorActionPreference = "Stop"

$jdk   = "C:\tools\android_toolchain\jdk\jdk-17.0.20.1+1"
$sdk   = "C:\tools\android_toolchain\sdk"
$bt    = Join-Path $sdk "build-tools\36.0.0"
$api19 = Join-Path $sdk "platforms\android-19\android.jar"   # 官方 API19 平台（编译 + 资源链接都用它）

$proj   = $PSScriptRoot
$src    = Join-Path $proj "src"
$res    = Join-Path $proj "res"
$assets = Join-Path $proj "assets"
$out    = Join-Path $proj "build"

$env:JAVA_HOME = $jdk
$env:PATH = (Join-Path $jdk "bin") + ";" + $env:PATH

if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$out\gen","$out\classes","$out\dex" | Out-Null

Write-Host "[1/7] aapt2 compile resources"
& "$bt\aapt2.exe" compile --dir $res -o "$out\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/7] aapt2 link (R.java + resources apk)"
& "$bt\aapt2.exe" link -o "$out\base.apk" -I $api19 `
    --manifest "$proj\AndroidManifest.xml" `
    --min-sdk-version 19 --target-sdk-version 19 `
    -R "$out\res.zip" --java "$out\gen" -A $assets --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/7] javac (bootclasspath = API19)"
$files = @()
$files += Get-ChildItem -Path $src -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$files += Get-ChildItem -Path "$out\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$argFile = "$out\javac.args"
$files | ForEach-Object { '"' + ($_ -replace '\\','/') + '"' } | Set-Content -Path $argFile -Encoding ASCII

& "$jdk\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 `
    -bootclasspath $api19 -classpath $api19 -d "$out\classes" "@$argFile"
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/7] d8 -> classes.dex (min-api 19)"
& "$jdk\bin\jar.exe" cf "$out\classes.jar" -C "$out\classes" .
& "$bt\d8.bat" --release --lib $api19 --min-api 19 --output "$out\dex" "$out\classes.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/7] pack classes.dex into apk"
Copy-Item "$out\base.apk" "$out\unsigned.apk" -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$out\unsigned.apk", 'Update')
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
    $zip, "$out\dex\classes.dex", "classes.dex",
    [System.IO.Compression.CompressionLevel]::NoCompression) | Out-Null
$zip.Dispose()

Write-Host "[6/7] zipalign"
& "$bt\zipalign.exe" -f 4 "$out\unsigned.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[7/7] sign (v1 JAR 签名，4.4 只认这个)"
$ks = Join-Path $proj "keystore\esp32ctl.keystore"
& "$bt\apksigner.bat" sign --ks $ks --ks-key-alias esp32 `
    --ks-pass pass:esp32ctl --key-pass pass:esp32ctl `
    --min-sdk-version 19 --max-sdk-version 30 `
    --out "$proj\ESP32Control-kk.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& "$bt\apksigner.bat" verify --print-certs "$proj\ESP32Control-kk.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

$apk = Get-Item "$proj\ESP32Control-kk.apk"
$kb = [math]::Round($apk.Length / 1024)
Write-Host "OK: $($apk.FullName)  $kb KB"
