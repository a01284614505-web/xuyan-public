# 續演 · Xuyan RP Play

基於 [RikkaHub](https://github.com/rikkahub/rikkahub) 3.3.1 獨立開發的原生 Android AI 用戶端，將原版聊天延伸為能主動聯繫、保留長篇故事、追溯記憶與協作創作的助手。

[快速上手](docs/quick-start-zh-tw.md) · [简体中文](README.md) · [English](README_EN.md) · [版本下載](https://github.com/a01284614505-web/xuyan-public/releases)

## 相較 RikkaHub 的新增與擴充

以 RikkaHub 3.3.1 為開發基線，以下介紹最新公開測試版 **4.0 Beta 2（208，世界書熱修）** 中可實際體驗的功能差異。

### 主動助手與可追溯記憶

- **從被動對話到主動聯繫**：授權的其他日常對話出現新決定、事項進展或待辦時，專屬助手可讀取對應證據和相關記憶，由判斷模型決定是否值得聯繫，再由表達模型主動發來訊息。
- **定時計畫與跟進**：助手可提出定時提醒或陪伴跟進草案，經使用者批准後作為本地背景任務執行，主動聯繫另有勿擾、暫停及頻率管理。
- **原文可追溯的記憶**：把原版檔案式記憶擴充為分類紀錄、來源證據、原文回看、鎖定和遺忘；在授權範圍內，同一助手可從不同對話召回相關記憶。
- **人際關聯與關係圖譜**：關聯人物、關係和相關記憶，透過本地關鍵字及語意混合檢索找到對應資料與原文。
- **持續整理**：Dreaming 產生記憶整理草案、保留來源，並支援專屬陪伴手記與記憶匯入匯出。

### RP 獨立故事與酒館相容

- **對話級故事**：在原版助手人設和訊息分支基礎上加入獨立 RP 對話，角色、使用者資料、預設和世界書各自儲存，可保留預設換卡、另開故事、選擇開場與故事分支。
- **角色卡庫**：將基礎卡片匯入擴充為 SillyTavern PNG/JSON 批次匯入、搜尋、收藏、標籤、預覽及角色立繪。
- **酒館預設與世界書**：新增 Chat Completion 預設組裝，依角色、位置、深度及順序注入提示詞；擴充世界書遞迴、次要關鍵字、優先級和預算，並可預覽實際請求。
- **巨集、變數與狀態延續**：相容部分酒館巨集、跨輪變數及 MVU/JSONPatch 介面，依所選劇情分支儲存和復原狀態。
- **劇情互動與美化**：擴充正規表示式為 RP 美化規則，支援靜態 HTML/CSS/SVG、部分酒館助手腳本、互動劇情選項和狀態顯示。

### 長篇創作與行動閱讀

- **故事與創作互通**：新增聊天中創作或匯入角色卡、開獨立故事，以及場外討論、選段回填、手稿閱讀和故事分支，讓長篇故事更便於延續與修改。
- **書頁與玻璃**：在原版版面基礎上新增兩種閱讀風格，版面參考 ChatGPT 與 Claude，獨立調整配色、桌布與閱讀體驗。
- **長文與 Markdown**：BetterText v0.1.8 擴充摺疊、註腳、GitHub Alert、Obsidian Callout 與 VuePress 容器，改善長訊息閱讀和窄螢幕輸入欄。

### 開發 Agent 與工作區

- **主 Agent 與子 Agent 分工**：在原版 Agent 工具鏈基礎上增加可分配的獨立子任務，依成員模型與任務依賴平行執行，顯示進度並彙整結果。
- **長任務資料庫**：儲存工具結果，支援分頁和長附件按需讀取，降低長對話重複攜帶全部工具資料的負擔，並擴充請求預算管理。
- **創作工作區**：擴充原版工作區，提供 Markdown 筆記本、本地草稿與離線快取，以及創作模式中的授權檔案存取。
- **GitHub 助手**：新增裝置授權、指定儲存庫與唯讀讀取程式碼／Issue 等資料，也可使用自有 Token。

### 日常多模型對話與媒體

- **更自然的交流**：在原版聊天基礎上擴充連續多則回覆、雙向即時插話、引用回覆、獨立停止、草稿復原和訊息版本收藏。
- **歷史與上下文**：擴充來源回顧、攜帶摘要的新分支及長對話預算管理。
- **媒體與檔案**：擴充圖片／影片產生服務接入、文件擷取轉換、選用視覺 OCR 和 Operit 原生聊天遷移。
- **原版多模型基礎**：保留 RikkaHub 的多服務商對話與模型切換，日常聊天可自選 OpenAI 相容、Anthropic、Gemini 等服務及助手獨立參數。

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
