# 童行選一選

給**語言發展需要支持的小朋友**使用的選擇輔助 Android App。大人輸入 2～4 個選項，小朋友在全螢幕的大按鈕上點選，App 會用台灣口音朗讀出來，並在每個字旁邊標上注音，幫助孩子表達「我要哪一個」，也順便熟悉文字。

本 App 是[童行（TotSide）](https://github.com/totside)的一員：對家長**永久免費**，不含廣告與內購。本 App 是幫助親子溝通的工具，不是醫療器材，也不提供任何治療效果。

## 功能

### 準備選項（大人使用）

- **手動輸入**：填寫 2～4 個選項，可以用語音輸入代替打字；「一口氣唸全部」可以一次說完所有選項，選項之間停頓一下，App 會自動分開。
- **常用選項**：常用的一組選項可以收藏起來，下次一鍵套用。
- **歷史紀錄**：自動記錄用過的選項，方便重複使用。
- **隨機排列**：可以打亂選項的順序，避免小朋友只記位置。

### 選擇畫面（小朋友使用）

- **橫向全螢幕**：選項等分整個畫面，按鈕夠大，小手也容易點到。
- **直書大字＋字旁注音**：使用接近教育部標準字形的楷體（芫荽）；注音以台灣常用讀音為準，並處理破音字與變調（「一」、「不」、三聲連讀）。
- **點選就朗讀**：點下去的選項會放大變色並唸出來。語音在進入畫面時就預先合成好，點下去立刻有聲音。
- **離線語音**：使用自行訓練的台灣口音語音模型，在手機上直接合成，不需要網路。
- **結束**：大人用一根手指在畫面上**向左滑過半個螢幕**，就會回到準備畫面；這個手勢小朋友不容易誤觸。

## 下載與安裝

1. 到 [Releases](https://github.com/totside/kid-choice/releases/latest) 下載最新版的 `kid-choice.apk`（或直接用[這個連結](https://github.com/totside/kid-choice/releases/latest/download/kid-choice.apk)下載）。
2. 在手機上打開下載的檔案；第一次安裝時，系統會要求允許「安裝未知來源的應用程式」，允許後即可安裝。
3. 更新時，直接安裝新版即可，原本的常用選項與歷史紀錄會保留。有新版本時，App 會在準備選項的畫面提示，按「下載新版」就會用瀏覽器下載安裝檔（1.0.0 之後的版本才有這個提示）。

**系統需求**：Android 7.0 以上、64 位元 ARM 處理器（近年的手機與平板幾乎都是）。

**確認安裝檔來源**：正式版的 APK 都以同一把金鑰簽章，憑證的 SHA-256 指紋是：

```
a6fc41ba3d912da758e433ffef7ba203c14870074ef9c54629d2679f35bf1e5e
```

## 隱私

- 選項內容、常用選項與歷史紀錄只存在手機上。
- 語音合成完全在手機上進行，不會上傳任何文字或聲音。
- **檢查更新**：App 每天最多一次向 GitHub 查詢最新的版本號，不會傳送任何使用者資料。
- 「語音輸入」使用的是手機系統內建的語音辨識服務（例如 Google），錄音會依該服務的規定處理；不使用語音輸入就不會錄音。
- **匿名使用數據**：為了改進 App，本 App 透過 Google Analytics for Firebase 收集匿名的使用數據；同意收集是免費使用的條件，目前沒有關閉的選項。
	- **不會收集**選項文字、語音內容，也不會收集姓名、聯絡方式等個人資料。
	- 不使用廣告 ID 與 Android ID，也關閉了廣告個人化；識別裝置只用一組隨機產生、存在手機上的匿名 ID，重新安裝 App 就會換一組新的。
	- 收集的內容：
		- **使用情形**：App 開啟與使用時間、切換畫面。
		- **準備選項的方式**：選項的數量、來源（手動輸入／常用選項／歷史紀錄）、是否開啟隨機排列、是否使用語音輸入或「一口氣唸全部」。
		- **選擇畫面**：點了第幾個選項、共有幾個選項、點了幾次、停留多久。
		- **更新**：查到新版本時的版本號，以及是否按了「下載新版」。
		- **語音引擎**：啟動花的時間、啟動失敗時的錯誤類型、合成一句話花的時間與字數（用來改善不同手機上的語音速度）。
		- **裝置資訊**：手機型號、晶片型號、Android 版本、App 版本、大致地區與語言（由 Google Analytics 自動收集）。
	- 沒有網路時，數據會先暫存在手機上，連上網路後再補傳。

## 開發

技術棧：Kotlin＋Jetpack Compose，語音引擎為 [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 的修改版（直接餵入音素，不經過內建的普通話 g2p）。

```powershell
.\gradlew.bat :app:assembleDebug     # 建置 debug 版
.\gradlew.bat :app:assembleRelease   # 建置正式版（需要簽章設定，見下方）
```

- 用 Android Studio 內建的 JBR（JDK 21）執行 Gradle，路徑設定在 `gradle.properties`。
- 語音引擎的原生函式庫只建置了 `arm64-v8a`，所以模擬器（多為 x86_64）無法執行，請用實機測試。

### 正式版簽章

在專案根目錄建立 `key.properties`（已被 `.gitignore` 排除，絕不可提交）：

```properties
storeFile=金鑰的絕對路徑（用 / 分隔）
storePassword=…
keyAlias=…
keyPassword=…
```

沒有這個檔案時，也可以用環境變數 `ANDROID_KEYSTORE_PATH`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD` 提供。兩者都沒有時，正式版會產生未簽章的 APK，不會退回使用 debug 金鑰。

### 使用數據（Firebase Analytics）

使用數據送到 Firebase 專案 `kid-puzzle-f0f39`（與 kid-puzzle 共用同一個 GA 資源）。設定檔是 `app/google-services.json`：

1. 到 [Firebase 主控台](https://console.firebase.google.com/project/kid-puzzle-f0f39/settings/general) →「專案設定」→「一般」→「你的應用程式」→「新增應用程式」→ Android。
2. Android 套件名稱填 `com.abstreamace.kidchoice`，暱稱可填「童行選一選」；SHA-1 不用填。
3. 下載 `google-services.json`，放到 `app/` 底下，重新建置即可。後面的「新增 Firebase SDK」等步驟程式已經做好，直接跳過。

沒有這個檔案時，App 仍可正常建置與執行，只是不送出任何數據（建置時會出現一行警告）。debug 版會在 logcat 的 `KidChoiceAnalytics` 標籤印出每個事件；要在 GA 的 DebugView 即時看到事件，執行 `adb shell setprop debug.firebase.analytics.app com.abstreamace.kidchoice`。

### 發布

```powershell
.\tools\release.ps1
```

腳本會依序檢查工作目錄是否乾淨、版本號是否已遞增，接著建置、驗證簽章、打上 git tag，再以 [GitHub CLI](https://cli.github.com/) 建立 Release 並上傳 APK。每次發布前，請先修改 `app/build.gradle.kts` 的 `versionName` 並遞增 `versionCode`。

### 其他工具

- `tools/icon/make_icon.py`：從 `tools/icon/source.jpg` 產生 adaptive icon 與舊版圖示。
- `tools/merge_font.py`：合併芫荽與霞鶩文楷，產生選擇畫面用的楷體字型。

## 授權

本專案的原始碼公開供閱讀，但**不是開放原始碼授權**（source-available）；除另有標示外，著作權人保留所有權利。

本 App 使用的第三方資料與元件，依各自的授權條款使用：

| 元件 | 用途 | 授權 |
|---|---|---|
| [zhuyin](https://github.com/taiwan-tts/zhuyin) | 注音資料與斷詞、變調規則 | 資料 CC BY-NC 4.0、程式碼 PolyForm Noncommercial 1.0.0 |
| 教育部《重編國語辭典修訂本》 | zhuyin 的字音來源 | 依教育部原始授權（CC BY-ND 3.0 TW，明示允許格式轉換及後續應用） |
| [MeloTTS](https://github.com/myshell-ai/MeloTTS) | 語音模型的基礎架構與預訓練權重 | MIT |
| [Vocos](https://github.com/gemelo-ai/vocos) | 語音模型解碼器的設計 | MIT |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) | 手機端語音推論（修改版） | Apache-2.0 |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) | 模型推論 | MIT |
| [芫荽 Iansui](https://github.com/ButTaiwan/iansui) | 選擇畫面的楷體字型（主體） | SIL Open Font License 1.1 |
| [霞鶩文楷 TC](https://github.com/lxgw/LxgwWenkaiTC) | 選擇畫面的楷體字型（補字） | SIL Open Font License 1.1 |
| [Google Analytics for Firebase](https://firebase.google.com/products/analytics) | 匿名使用數據 | Firebase／Google APIs 服務條款 |

注音資料引用自教育部《重編國語辭典修訂本》與 [zhuyin](https://github.com/taiwan-tts/zhuyin) 專案。
