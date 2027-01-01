# 續演 · Xuyan RP Play

基於 [RikkaHub](https://github.com/rikkahub/rikkahub) 3.3.1 獨立開發的原生 Android AI 用戶端，結合日常對話、酒館角色扮演、長期記憶、主動陪伴與多 Agent 協作，可自選模型服務。

[快速上手](docs/quick-start-zh-tw.md) · [简体中文](README.md) · [English](README_EN.md) · [版本下載](https://github.com/a01284614505-web/xuyan-public/releases)

## 功能介紹

以下以最新公開測試版 **4.0 Beta 2（208，世界書熱修）** 為參考。

### 日常多模型聊天

- **自選模型**：支援 OpenAI 相容、Anthropic 與 Gemini 等模型服務，助手可獨立設定模型及參數。
- **即時交流**：支援連續回覆、即時插話、引用回覆、獨立停止及草稿復原。
- **對話管理**：支援訊息版本收藏、歷史回顧、上下文預算及攜帶摘要的新分支。

### RP 角色扮演與創作

- **獨立故事**：每個對話獨立管理角色、預設、世界書及 RP 狀態，支援保留預設換角色與獨立開檔。
- **角色卡庫**：支援 SillyTavern PNG/JSON 角色卡批次匯入、預覽、搜尋、收藏、標籤、備選開場與角色立繪。
- **酒館預設與世界書**：支援 Chat Completion 預設、提示詞角色與深度順序、部分巨集和變數、世界書常駐／關鍵字／遞迴觸發及請求預覽。
- **美化與互動**：支援正規表示式美化、靜態 HTML/CSS/SVG、部分酒館助手腳本、MVU/JSONPatch 及互動劇情狀態列。
- **長篇創作**：支援場外討論、內容回填、手稿閱讀、故事分支與狀態復原。

### 陪伴與記憶

- **長期記憶**：分類儲存、原文溯源、關係圖譜、關鍵字與本地語意混合檢索，以及記憶鎖定、遺忘和匯入匯出。
- **Dreaming**：支援記憶整理草稿、來源驗證與獨立陪伴手記。
- **主動陪伴**：專屬助手可依授權對話主動聯繫，支援獨立判斷／表達模型、勿擾時段、頻率與背景任務紀錄。

### 開發 Agent 與工作區

- **多 Agent 協作**：任務可分配給不同成員，支援獨立上下文、模型路由、平行作業、依賴與結果彙整。
- **工具與工作區**：支援 MCP、Skills、工作區檔案存取、Markdown 筆記本、本地草稿及創作模式。
- **工具資料庫**：支援工具結果持久儲存、分頁讀取、按需展開附件及請求預算管理。
- **GitHub 助手**：支援裝置授權、指定儲存庫與唯讀存取，也可使用自有 Token。

### 行動閱讀與媒體

- **介面個人化**：原版、書頁和玻璃三種版面獨立搭配配色與桌布，改善窄螢幕版面及輸入欄。
- **閱讀排版**：BetterText v0.1.8 擴充 Markdown 摺疊、註腳、GitHub Alert、Obsidian Callout 與 VuePress 容器。
- **媒體創作**：支援透過相容服務產生圖片和影片，並提供語音服務、文件擷取與轉換及選用視覺 OCR。
- **歷史遷移**：支援 Operit 原生聊天紀錄匯入、備份與復原。

## 最近更新

### 4.0 Beta 2（208） · 2026-12-30

- 最佳化 RP 換卡、預設隔離、獨立故事及請求組裝，改善酒館助手橋接與互動頁面狀態。
- 新增引用回覆、摘要分支、長附件按需讀取、記憶匯入匯出及工作區檔案連結。
- 更新 BetterText，改善 Markdown 與長訊息閱讀。
- 修正 Android 10 的 RP 正規表示式初始化當機及一般聊天切換模型時的儲存問題。
- **世界書熱修**：修正遞迴視窗計算造成的世界書介面、相容報告及請求組裝當機，通過專項回歸及維護者實機驗證。

### 歷史版本

| 版本 | 主要更新 |
| --- | --- |
| [206 RP 預覽](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-206-rp-preview) | 修正多服務商請求提示詞遺失，改善角色卡與預設美化，分離書頁／玻璃版面配色。 |
| [205 穩定版](docs/release-notes/205.md) | 工具資料庫、請求預算、RP 美化、即時插話與 GitHub 裝置授權。 |
| [204](docs/release-notes/204.md) · [204 發行頁](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-204-stability) | 專屬主動陪伴、長附件讀取、思考摘要與實驗性 GPT-Live 前景語音。 |
| [203](docs/release-notes/203.md) | 雙向即時對話、連續回覆、筆記本快取、酒館／MVU 及 RP 介面。 |
| [202](docs/release-notes/202.md) · [201](docs/release-notes/201.md) | Operit 聊天遷移、主動陪伴、草稿與創作模式。 |

[207 歷史測試版](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-207-beta.1-test) · [208 原始測試版封存](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-test) · [全部歷史版本](https://github.com/a01284614505-web/xuyan-public/releases)

## 下載與安裝

| 管道 | 版本 | 下載 |
| --- | --- | --- |
| 穩定版 | 3.3.1（205） · 2026-12-26 | [下載](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability) |
| 最新測試版 | 4.0 Beta 2（208） · 世界書熱修 · 2026-12-30 | [ARM64 下載](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-world-hotfix-test) |

Android 8.0 以上；ARM64 適合多數手機，Universal 資產涵蓋 ARM64 與 x86_64（以各 Release 提供的資產為準）。套件名稱 `app.xuyan.rpplay1`，正式套件更新須具相同套件名稱與簽章，發行頁 `SHA256SUMS.txt` 用於檔案完整性驗證，簽章驗證見[發行驗證](docs/next-release-verification.md)，建議先備份。GitHub Release 為公開分發入口。

[快速上手](docs/quick-start-zh-tw.md)

**內測紀錄：** 210 為歷史內部簽章測試版，211/212 屬於後續開發及驗證階段，公開下載以本頁 205/208 為準。

**相容範圍：** 酒館腳本、複雜互動 HTML 與舊版 WebView 的支援以對應公開版本和[相容說明](docs/rp-tavern-runtime.md)為準。

## 功能及原始碼對照

[**功能及原始碼對照（Markdown · 105 項）**](docs/feature-comparison-210.md)

這份歷史開發對照涵蓋公開 208 與當時內部 210/211 紀錄；內部紀錄與公開版本分開。公開 208 的 ARM64 安裝包為 15.60 MiB，較 RikkaHub 3.3.1 淨增加 40,149 行正式 Kotlin/Java 原始碼，詳見[208 開發差異明細](docs/development-comparison-4.0-beta.md)及[逐檔案差異](docs/development-diff-4.0-beta.tsv)。

## 文件與開發

- 使用說明：[快速上手](docs/quick-start-zh-tw.md) · [對話級 RP](docs/rp-lite.md) · [主動陪伴](docs/proactive-companion.md) · [創作模式](docs/creative-mode.md) · [GitHub 助手](docs/proactive-companion-github.md)
- 相容與美化：[酒館執行環境](docs/rp-tavern-runtime.md) · [原生 MVU](docs/rp-mvu-native.md) · [RP 美化](docs/rp-beautification.md)
- 開發資料：[工程規範](AGENTS.md) · [建置與驗證紀錄](docs/ci-workflows/xuyan-205-stability-release.yml) · [更新分發](docs/update-distribution-interface.md) · [發行驗證](docs/next-release-verification.md)

技術堆疊：Kotlin、Jetpack Compose / Material 3 Expressive、Koin、Room、DataStore、OkHttp、kotlinx.serialization 與 QuickJS。

## 致謝與授權

本專案基於 [RikkaHub（rikkahub/rikkahub）](https://github.com/rikkahub/rikkahub) 獨立開發，遵循 [GNU Affero General Public License v3.0（AGPL-3.0）](LICENSE)。感謝上游與各元件作者；第三方權利、授權及修改說明見 [NOTICE](NOTICE.md)。酒館及 MVU 文件參考相容介面，第三方範例外掛不隨應用程式分發。

[公開原始碼來源](docs/public-source-provenance.md) · [204 對應原始碼](third_party/CORRESPONDING-SOURCE-204.md) · [205 對應原始碼](third_party/CORRESPONDING-SOURCE-205.md) · [安全說明](SECURITY.md) · [隱私說明](PRIVACY.md)。續演相關問題請在本儲存庫回報，使用已去識別化的紀錄；軟體依授權免責聲明提供。
