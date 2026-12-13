# OmniChat Android

OmniChat 是支援多人討論的 Android App，將各自的語音即時轉成文字，並同步顯示成員發言與 AI 回覆。

新增的錄音上傳模式仍待建置及實機測試；既有功能的驗證不代表新模式已通過。

## 下載與相關專案

- [APK 測試版下載](https://github.com/ThorSheep/OmniChat-Android/releases)
- [Android 原始碼](https://github.com/ThorSheep/OmniChat-Android)
- [後端與 Web 倉庫](https://github.com/Evan1003/OmniChat)（需具備存取權）
- [GitHub Actions 建置進度](https://github.com/ThorSheep/OmniChat-Android/actions/workflows/release.yml)

## 主要功能

- 多伺服器設定，可選擇預設 API 網址或自行輸入。
- 帳號註冊、登入、改名、修改密碼及學生／老師／管理員身分顯示。
- 保存多個討論室入口，使用六碼代碼加入，一次參與一個討論室。
- 新增討論室時可掃描 Web 顯示的 QR Code，自動填入六碼代碼。
- 儲存入口時自動查詢討論室名稱；錯誤或已關閉的代碼會顯示提示且不新增入口，不影響目前討論。
- 即時語音轉文字，支援手機麥克風、系統已配對的藍牙耳機及背景收音。
- 可切換系統辨識或分段錄音上傳；錄音上傳支援本機待送保存及依序重試。
- 多人成員狀態、AI 文字回覆、斷線同步與待送文字處理。
- 側邊逐字稿面板、自己的發言標示及可收起的討論畫面。
- 遠端討論紀錄、本機逐字稿，以及淺色／深色／跟隨系統主題。
- 自動檢查 GitHub 新版，提供下載進度、校驗與系統確認安裝；「我的」也可手動檢查。

## 開始使用

1. 安裝 APK，在「我的」新增伺服器，選擇預設項目或填入 HTTPS API 網址。
2. 註冊或登入帳號。
3. 在「討論室」手動輸入或掃描 QR Code，按「儲存」自動查詢名稱並保存入口，再點選並確認加入。QR Code 不含伺服器資訊，請先選對伺服器並登入。
4. 按「開始收音」，透過「逐字稿」按鈕查看文字；可隨時停止收音。
5. 收起討論後可切換其他頁面，從底部狀態列返回；過往內容可在「紀錄」查詢。

收起畫面或關閉逐字稿不會停止收音；「退出討論室」會停止收音並離開。

「我的 → 收音設定」可在停止收音後切換辨識模式，預設為系統辨識。錄音上傳模式需後端支援 `/rooms/{roomId}/speech`，會將 PCM16 分段錄音送至所選伺服器及其辨識服務；約停頓 0.7 秒切段，暫不提供即時暫存文字。錄音時顯示實際輸入來源與音量，不保證排除旁人說話。

已完成切段的離線錄音保留在 App 私有空間，上傳前確認原帳號及討論室；首次仍需在線上完成加入。錄音空間上限 50 MiB，滿時停止新錄音，既有資料保留。成功或空白辨識回執保存後刪除音檔；失敗會保留，不能因切換帳號／伺服器而改送。程序被終止後，需重新開啟 App 並恢復原討論室才能繼續處理，尚未結算的段落不保證保留。更換模式不會把原本待送錄音改成文字送出。

伺服器網址失效時，可在「我的」點選該伺服器 →「移除」→「僅從本機移除」，不需連線即可清除該設定與本機登入憑證，但無法確認遠端已登出。逐字稿與待送文字會保留；移除後待送文字不會自動補送，也不會改送其他伺服器。若尚有重要文字未送出，請先取消移除。

## 開發與建置

- Android 8.0（API 26）以上。
- 使用 Kotlin、Jetpack Compose；建置需要 JDK 17 與 Android SDK 35。
- 以 Android Studio 開啟專案、完成 Gradle Sync，再執行 Assemble app；APK 位於 `app/build/outputs/apk/debug/`。
- Windows 也可執行：

```powershell
.\gradlew.bat :app:assembleDebug
```

開發規範見 [AGENTS.md](AGENTS.md)。`server/` 是保留的舊測試服務，正式後端請使用上方獨立倉庫。

預設伺服器清單位於 [server_presets.json](app/src/main/assets/server_presets.json)。根節點為陣列，每筆使用字串 `name`（顯示名稱）與 `baseUrl`（HTTPS API 網址）；請勿填 Web 前端網址。清單上限為 64 KiB、100 筆。

支援遠端清單的 App 在開啟「新增伺服器」時，會從此檔的 [main 分支公開網址](https://raw.githubusercontent.com/ThorSheep/OmniChat-Android/main/app/src/main/assets/server_presets.json) 背景更新，並提供「重新整理清單」。首次需安裝支援此功能的新版；之後修改 JSON 並推送 main 即可，不必另外發布 APK，上游快取可能使變更稍晚出現。更新失敗時使用有效快取或 App 內建清單，仍可手動輸入。清單更新不會覆寫表單內容或已保存的伺服器設定。

發布版使用固定簽章，需設定 `ANDROID_KEYSTORE_PATH`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD` 環境變數，再執行 `:app:assembleRelease`。CI 使用相同金鑰，額外透過 `ANDROID_KEYSTORE_BASE64` Secret 還原；金鑰及密碼不放入倉庫。請安全備份金鑰，Debug APK 與發布版簽章不同。

## 使用限制

- 系統語音辨識可能依裝置需要網路，辨識重新啟動時可能有提示音。
- Cloudflare Quick Tunnel 測試網址可能變動，可在 App 編輯伺服器設定。
- 自 v0.1.2 起的發布流程改用固定 Release 簽章；相同簽章且較高 versionCode 才能覆蓋更新。舊 Debug 私鑰未保存時，首次轉換可能仍需重新安裝，不能保證保留原安裝資料。
- 開啟 App 或從背景返回時檢查更新，包含 Pre-release；切換分頁或旋轉畫面不重複檢查。有新版本會提示，按「下載並安裝」後下載及驗證，停止收音並保存資料，再開啟 Android 安裝確認；有待送文字時會先詢問。背景下載完成會等返回 App 才繼續，首次授權「允許此來源」後會自動接續安裝。安裝仍需使用者在 Android 確認；取消後可從「我的 → App 更新」重試。
- QR 掃描依賴 Google Play 服務，首次使用可能需要網路下載模組；不可用時可手動輸入。
- 系統辨識模式只向 OmniChat 後端提交文字；錄音上傳模式會傳送音訊。舊測試討論室維持系統辨識。
- 錄音模式使用音量與靜音切段，非聲紋辨識；藍牙路由、短句、中英混用與離線補送需實機確認。後端目前仍可能在逾時重送時重複轉錄／計費，序列上傳無法完全排除。
