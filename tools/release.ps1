# 本機發布：建置正式版 APK、驗證簽章、打 git tag、建立 GitHub Release 並上傳 APK。
#
# 用法（專案根目錄）：.\tools\release.ps1 [-DryRun]
#   -DryRun：只建置與檢查，不打 tag、不推送、不建立 Release。
#
# 發布前：修改 app/build.gradle.kts 的 versionName，並遞增 versionCode（腳本會檢查是否比上一版大）。
# 需要：key.properties（或對應的環境變數，見 README）、GitHub CLI（gh，已登入）。

param(
	[switch]$DryRun
)

# 不設成 Stop：Windows PowerShell 5.1 裡，外部程式（git、gradle、flutter）只要寫了任何 stderr（即使是警告或 2>$null），
# 在 Stop 模式下都會變成致命錯誤。外部程式一律以 $LASTEXITCODE 判斷成敗，PowerShell 指令另外加 -ErrorAction Stop。
$ErrorActionPreference = "Continue"
Set-Location (Split-Path $PSScriptRoot -Parent)

# 正式金鑰憑證的 SHA-256 指紋（與 README 相同）；簽章不符就中止，避免發布了別把金鑰簽的 APK
$ExpectedCert = "a6fc41ba3d912da758e433ffef7ba203c14870074ef9c54629d2679f35bf1e5e"
$AppFileName = "kid-choice"  # 與 repo 名稱（程式代號）一致

function Fail($msg) {
	Write-Host "✗ $msg" -ForegroundColor Red
	exit 1
}

# ---- 1. 工作目錄必須乾淨：APK 要對應到確切的 commit ----
$dirty = git status --porcelain
if ($dirty) {
	Fail "工作目錄有尚未提交的變更，請先提交：`n$($dirty -join "`n")"
}
$commit = (git rev-parse --short HEAD).Trim()

# ---- 2. 讀取版本號，檢查 tag 不存在、versionCode 比上一版大 ----
$gradle = Get-Content app/build.gradle.kts -Raw -Encoding UTF8
if ($gradle -notmatch 'versionName\s*=\s*"([^"]+)"') { Fail "讀不到 versionName" }
$version = $Matches[1]
if ($gradle -notmatch 'versionCode\s*=\s*(\d+)') { Fail "讀不到 versionCode" }
$versionCode = [int]$Matches[1]
$tag = "v$version"

git fetch --tags --quiet 2>$null
if (git tag --list $tag) { Fail "tag $tag 已經存在，請先修改 versionName" }

# 上一個版本 tag（依版本號排序取最大）；沒有任何 tag（第一次發布）時是空的
$prevTag = git tag --list "v*" --sort=-v:refname | Select-Object -First 1
if ($prevTag) {
	$prevGradle = git show "${prevTag}:app/build.gradle.kts"
	if (($prevGradle -join "`n") -match 'versionCode\s*=\s*(\d+)') {
		$prevCode = [int]$Matches[1]
		if ($versionCode -le $prevCode) { Fail "versionCode $versionCode 沒有比上一版（$prevTag 的 $prevCode）大，已安裝的使用者會無法更新" }
	}
	Write-Host "上一版：$prevTag"
}
Write-Host "準備發布 $tag（versionCode $versionCode，commit $commit）"

# ---- 3. 建置並驗證簽章 ----
.\gradlew.bat :app:assembleRelease
if ($LASTEXITCODE -ne 0) { Fail "建置失敗" }
$apk = "app/build/outputs/apk/release/app-release.apk"
if (-not (Test-Path $apk)) { Fail "找不到已簽章的 APK（只有未簽章版？請確認 key.properties）" }

$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$buildTools = Get-ChildItem (Join-Path $sdk "build-tools") -Directory | Sort-Object { [version]$_.Name } | Select-Object -Last 1
$certs = & (Join-Path $buildTools.FullName "apksigner.bat") verify --print-certs $apk 2>$null
if ($LASTEXITCODE -ne 0) { Fail "apksigner 驗證失敗" }
$digest = ($certs | Select-String "certificate SHA-256 digest: (\w+)").Matches[0].Groups[1].Value
if ($digest -ne $ExpectedCert) { Fail "簽章憑證不符：$digest（預期 $ExpectedCert）" }
Write-Host "✓ 簽章正確"

$outDir = "build/release"
New-Item -ItemType Directory -Force $outDir -ErrorAction Stop | Out-Null
# 檔名固定（不含版本號）：GitHub 的 releases/latest/download/<檔名> 永遠指向最新版，官網的下載按鈕不必隨版本更新
$outApk = Join-Path $outDir "$AppFileName.apk"
Copy-Item $apk $outApk -Force -ErrorAction Stop
$apkHash = (Get-FileHash $outApk -Algorithm SHA256).Hash.ToLower()
$sizeMB = [math]::Round((Get-Item $outApk).Length / 1MB, 1)
Write-Host "✓ $outApk（$sizeMB MB，SHA-256 $apkHash）"

# ---- 4. 發布說明 ----
$notes = @"
## 安裝

1. 下載下方的 ``$AppFileName.apk``。
2. 在手機上打開下載的檔案；第一次安裝時，系統會要求允許「安裝未知來源的應用程式」，允許後即可安裝。
3. 已經安裝舊版的話，直接安裝新版即可，常用選項與歷史紀錄會保留。

系統需求：Android 7.0 以上、64 位元 ARM 處理器。

## 確認安裝檔

- APK 的 SHA-256：``$apkHash``
- 簽章憑證的 SHA-256：``$ExpectedCert``

## 資料來源

注音資料引用自教育部《重編國語辭典修訂本》與 [zhuyin](https://github.com/taiwan-tts/zhuyin) 專案；第三方元件的授權見 [README](https://github.com/totside/kid-choice#授權)。
"@
$notesFile = Join-Path $outDir "notes-$version.md"
# 不用 Out-File -Encoding utf8：Windows PowerShell 5.1 一定會加 BOM，GitHub 會因此認不出第一行的標題
[System.IO.File]::WriteAllText((Join-Path (Get-Location) $notesFile), $notes, (New-Object System.Text.UTF8Encoding $false))

if ($DryRun) {
	Write-Host "（DryRun：不打 tag、不推送、不建立 Release。發布說明在 $notesFile）"
	exit 0
}

# ---- 5. 打 tag、推送、建立 Release ----
git tag -a $tag -m "童行選一選 $version"
git push origin $tag
if ($LASTEXITCODE -ne 0) { Fail "推送 tag 失敗（tag 已在本機建立，可用 git tag -d $tag 刪除後重試）" }
gh release create $tag $outApk --title "童行選一選 $version" --notes-file $notesFile
if ($LASTEXITCODE -ne 0) { Fail "建立 Release 失敗（tag 已推送，可修正後用 gh release create 重試）" }
Write-Host "✓ 已發布 $tag" -ForegroundColor Green
