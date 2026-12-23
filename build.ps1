# build.ps1 - builds Kovox without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
param(
  [string]$Sdk = "$env:USERPROFILE\android-sdk",
  [string]$JdkRoot = "C:\Program Files\Microsoft",
  [string]$VersionName = ""   # defaults to what is in the VERSION file
)
$ErrorActionPreference = "Continue"
$Root = $PSScriptRoot
if (-not $VersionName) { $VersionName = (Get-Content "$Root\VERSION" -TotalCount 1).Trim() }
if ($VersionName -notmatch '^(\d{1,2})\.(\d{1,2})\.(\d{1,2})$') { throw "Version must look like 1.2.3" }
# Same sum as Updater.versionNumber: Android only installs an update with a higher code.
$VersionCode = [int]$Matches[1] * 10000 + [int]$Matches[2] * 100 + [int]$Matches[3]
if (-not (Test-Path "$JdkRoot\jdk-*")) { $JdkRoot = "$env:USERPROFILE\jdk" }
$jdk = Get-ChildItem $JdkRoot -Directory -Filter "jdk-*" | Sort-Object Name -Descending | Select-Object -First 1
$env:JAVA_HOME = $jdk.FullName
$javac = Join-Path $jdk.FullName "bin\javac.exe"
$jar = Join-Path $jdk.FullName "bin\jar.exe"
$keytool = Join-Path $jdk.FullName "bin\keytool.exe"
$bt = Get-ChildItem "$Sdk\build-tools" -Directory | Sort-Object Name -Descending | Select-Object -First 1
$plat = Get-ChildItem "$Sdk\platforms" -Directory | Sort-Object Name -Descending | Select-Object -First 1
$androidJar = Join-Path $plat.FullName "android.jar"
$aapt2 = Join-Path $bt.FullName "aapt2.exe"
$aapt = Join-Path $bt.FullName "aapt.exe"
$zipalign = Join-Path $bt.FullName "zipalign.exe"
$apksigner = Join-Path $bt.FullName "apksigner.bat"
$d8 = Join-Path $bt.FullName "d8.bat"

$ks = "$Root\signing\reader.jks"
$pwFile = "$Root\signing\KEYSTORE-PASSWORD.txt"
if (-not (Test-Path $ks)) {
  $pw = -join ((48..57) + (65..90) + (97..122) | Get-Random -Count 24 | ForEach-Object { [char]$_ })
  [System.IO.File]::WriteAllText($pwFile, "password: $pw`n")
  & $keytool -genkeypair -keystore $ks -alias reader -keyalg RSA -keysize 3072 -validity 36500 `
    -storepass $pw -keypass $pw -dname "CN=Reader" 2>&1 | Out-Null
}
$pw = (Select-String -Path $pwFile -Pattern 'password:\s*(\S+)').Matches[0].Groups[1].Value

$out = "$Root\out"
Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$out\gen", "$out\obj", "$out\dex" | Out-Null

& $aapt2 compile --dir "$Root\res" -o "$out\res.zip"
if ($LASTEXITCODE) { throw "aapt2 compile failed" }
& $aapt2 link -o "$out\base.apk" -I $androidJar --manifest "$Root\AndroidManifest.xml" `
  --java "$out\gen" --min-sdk-version 24 --target-sdk-version 35 `
  --version-code $VersionCode --version-name $VersionName "$out\res.zip"
if ($LASTEXITCODE) { throw "aapt2 link failed" }

$src = @(Get-ChildItem "$Root\src", "$out\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$ErrorActionPreference = "Continue"
& $javac --release 11 -classpath $androidJar -d "$out\obj" -encoding UTF-8 -nowarn $src 2>&1 | Where-Object { $_ -notmatch '^Note:' }
if ($LASTEXITCODE) { throw "javac failed" }
& $jar cf "$out\classes.jar" -C "$out\obj" .
& $d8 --min-api 24 --lib $androidJar --output "$out\dex" "$out\classes.jar"
if ($LASTEXITCODE) { throw "d8 failed" }
Copy-Item "$out\base.apk" "$out\unsigned.apk"
Push-Location "$out\dex"
& $aapt add "$out\unsigned.apk" classes.dex | Out-Null
Pop-Location
& $zipalign -f 4 "$out\unsigned.apk" "$out\aligned.apk"
& $apksigner sign --ks $ks --ks-key-alias reader --ks-pass "pass:$pw" --out "$Root\Kovox.apk" "$out\aligned.apk"
if ($LASTEXITCODE) { throw "apksigner failed" }
Remove-Item "$Root\Kovox.apk.idsig" -ErrorAction SilentlyContinue
Write-Host "BUILT -> $Root\Kovox.apk"
