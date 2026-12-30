# 續演 · Xuyan RP Play

**讓對話不止於一問一答。**

面向日常 AI 對話、陪伴、沉浸式角色扮演、長篇創作與 Agent 工作流程的原生 Android 用戶端。自由選擇模型、設定助手與角色，建立可以自然延續的對話空間。

[简体中文](README.md) · [English](README_EN.md) · [版本記錄與下載](https://github.com/a01284614505-web/xuyan-public/releases)

續演基於 [RikkaHub](https://github.com/rikkahub/rikkahub) 3.3.1 獨立開發，感謝原專案及其貢獻者。

## 下載與安裝

| 發佈渠道 | 版本 | 下載 |
| --- | --- | --- |
| 穩定版 | 3.3.1 (205) · 2026-12-26 | [下載](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability) |
| 最新測試版 | 4.0 Beta 2 (208) · 世界書熱修 · 2026-12-30 | [ARM64 下載](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-world-hotfix-test) |

- 支援 Android 8.0 以上。大多數手機請選擇 ARM64；Universal 包含 ARM64 及 x86_64。
- 透過 GitHub Release 發佈，請確保網路可連線至 GitHub 及附件下載網域。
- 升級前先匯出備份，再覆蓋安裝相同套件及簽章的續演 RP Play（`app.xuyan.rpplay1`）；可使用 `SHA256SUMS.txt` 驗證安裝包。
- 應用更新入口：「設定 → 關於 → 續演應用更新」。205 預設採用公開更新源；舊版或曾手動設定更新源的使用者可選擇 `a01284614505-web/xuyan-public`。

## 功能介紹

以下功能以 208 世界書熱修測試版為準。

### 角色扮演與創作

- 每個對話皆可獨立設定角色、預設、世界書與 RP 開關；保留預設更換角色，或以同一配置建立獨立故事存檔。
- 支援 SillyTavern PNG/JSON 角色卡、批次匯入、搜尋、收藏、標籤、預覽、替代開場及角色立繪。
- 支援 Chat Completion 預設、提示詞順序與深度、部分跨輪巨集，以及世界書觸發詞、常駐、遞迴、掃描深度及預算，並可預覽實際請求。
- 支援編輯正規表示式、靜態 HTML/CSS/SVG 排版、酒館助手相容指令碼、部分 MVU/JSONPatch 與 Zod 介面，以及互動劇情選項和變數狀態。
- 支援場外討論、選取討論內容回到故事、拼稿閱讀、重新生成及獨立故事分支。

### 對話與陪伴

- 助手級連續回覆、即時插話、引用回覆、獨立停止、草稿恢復及訊息版本收藏。
- 長期記憶分類、來源追蹤、記憶圖譜、混合檢索、鎖定與遺忘、Dreaming 整理及助手級記憶匯入匯出。
- 專屬陪伴助手可根據授權對話中的事件主動聯絡；支援判斷模型、表達模型、勿擾、頻率及背景任務設定。
- 支援公開思考摘要滾動顯示、歷史回讀及僅攜帶壓縮摘要建立分支。

### Agent 與工作區

- 多 Agent 協作、獨立任務、成員模型選擇、平行處理、依賴關係、進度及成果彙整。
- 長工具資料庫、搜尋結果分頁、附件按需讀取、上下文預算及跨對話審批。
- Markdown 筆記本、本機草稿、離線快取、工作區檔案及創造模式。
- GitHub 唯讀外掛支援裝置碼登入、選擇授權倉庫和手動 Token。
- 支援 Operit 對話匯入、PDF/DOCX/Markdown/TXT 文字擷取及文件轉換，以及選用視覺 OCR。

### 介面與閱讀

- 原版、書頁、玻璃三種布局，配色獨立設定，支援自訂桌布及文字對比。
- 改善懸浮工具列、自動伸縮輸入框、窄螢幕布局與 RP 設定。
- 支援 GitHub Alert、Obsidian Callout、VuePress 容器、摺疊區塊、註腳；BetterText 更新至 v0.1.8。

## 最近更新

### 4.0 Beta 2 (208) · 2026-12-30

- 改善 RP 換卡、預設隔離、獨立存檔及提示詞組裝。
- 完善酒館助手橋接與互動頁面狀態處理。
- 支援引用回覆、僅攜帶壓縮摘要建立分支、長附件按需讀取、記憶匯入匯出及開啟訊息內工作區檔案。
- 更新 BetterText，改善 Markdown 與長內容閱讀。
- 修復 207 在 Android 10 初始化 RP 正規表示式時的閃退，以及一般對話切換模型的儲存問題。
- **世界書熱修：** 修復開啟世界書時的遞迴閃退及相容報告、請求組裝中的相關計算。專項測試通過，維護者已實機確認。

[208 世界書熱修](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-world-hotfix-test)

### 3.3.1 (206) · RP 與介面預覽

- 修復 Responses、Anthropic Messages 及 Gemini 多段系統提示詞遺失，保留角色設定、文風約束與預設指令。
- 改善預設和角色卡美化規則匯入及顯示。
- 將書頁、玻璃布局和各自配色分離。

[206 預覽](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-206-rp-preview)

### 3.3.1 (205) · 2026-12-26

- 持久化工具資料及附件按需回讀；支援分頁、容量及清理設定。
- 改善上下文預算與審批、同輪授權、RP 獨立設定及跨助手確認。
- 改善即時插話、公開思考摘要、RP 排版及玻璃布局。
- GitHub 裝置碼授權後選擇倉庫，接入獨立公開更新源。

[完整版本說明](docs/release-notes/205.md) · [下載](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability)

### 3.3.1 (204) · 2026-12-25

- 新增搜尋結果本機摘錄、分頁回讀與長上下文送出確認。
- 改善即時文字、公開思考摘要；新增事件驅動專屬陪伴助手。
- 加入實驗性持續推理及 GPT-Live 前景語音（需相容服務及可信中繼）。

[完整版本說明](docs/release-notes/204.md) · [下載](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-204-stability)

### 更早版本

- [207 Beta 1](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-207-beta.1-test)：歷史測試候選，建議試用 208 熱修。
- [203 · 2026-12-24](docs/release-notes/203.md)：雙向即時對話、連續回覆、筆記本快取、酒館助手與 MVU 相容。
- [202 · 2026-12-23](docs/release-notes/202.md)：Operit 對話匯入。
- [201 · 2026-12-23](docs/release-notes/201.md)：主動陪伴、草稿恢復、歷史清理、GitHub 外掛與創造模式。

## 第一次使用

1. 安裝 APK，於設定新增模型供應商，填入 Base URL、API Key 及模型 ID。
2. 新建助手與對話，選擇模型開始聊天。
3. 體驗 RP：空白對話 → ⋮ → 角色與 RP 設定 → 匯入角色卡或預設 → 選擇開場、確認條目順序 → 開啟 RP 並儲存。
4. 體驗陪伴：設定 → 主動陪伴，選擇助手、模型及聯絡偏好。
5. 遷移 Operit：匯出原生對話 JSON（每檔不超過 16 MiB），於設定 → 匯入與備份 → 本機，選擇 Operit 對話匯入。

## 開發資料

截至 2026-12-30，相較 RikkaHub 3.3.1，208 熱修的正式 Kotlin/Java 生產程式碼淨增 **40,149 行**，ARM64 安裝包為 **15.60 MiB**。

[開發對照明細](docs/development-comparison-4.0-beta.md) · [逐檔案變更](docs/development-diff-4.0-beta.tsv) · [RP 設定](docs/rp-lite.md) · [主動陪伴](docs/proactive-companion.md) · [酒館運行環境](docs/rp-tavern-runtime.md) · [更新發佈](docs/update-distribution-interface.md)

測試前建議備份。舊版 WebView 互動頁與複雜第三方酒館擴充仍在相容驗證階段；詳細功能範圍、建置、測試與操作文件請參閱[簡體中文完整說明](README.md)。

## 致謝與授權

本專案依 [AGPL-3.0](LICENSE) 發佈，保留原上游及各組件作者的權利與聲明。修改及對應原始碼詳見 [NOTICE](NOTICE.md)，[204 對應原始碼](third_party/CORRESPONDING-SOURCE-204.md) 及 [205 對應原始碼](third_party/CORRESPONDING-SOURCE-205.md)。

問題請回報續演倉庫，附上版本、裝置、重現步驟與去識別化紀錄。[安全說明](SECURITY.md) · [隱私與資料處理](PRIVACY.md)。
