# 續演 · Xuyan RP Play

基於 [RikkaHub](https://github.com/rikkahub/rikkahub) 獨立開發的 Android AI 對話用戶端，面向日常陪伴、長篇寫作、角色扮演及自訂模型。並非 RikkaHub 官方版本。

- 目前版本為 3.3.1 (205)，請由 [205 Release](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability) 下載已驗證的原版簽名 APK，支援 Android 8.0 以上及 ARM64。部分版本提供同時包含 x86_64 的 Universal 版本。204 仍可下載；205 僅 GitHub 直連下載，不提供鏡像，網路無法訪問時可能下載失敗。
- 可匯入 SillyTavern 角色卡及 Chat Completion 預設，獨立啟用 RP；203 加入受限酒館助手腳本及原生靜態 MVU 支援，非完整網頁插件相容環境。
- 主動陪伴、連續回覆、雙向即時對話、自訂模型、筆記快取與本地草稿等功能依版本及授權提供。RP 多條訊息預設關閉。
- 升級前請匯出對話備份，不要先解除安裝。歷史 3.3.1 預發佈包未遷移至本倉庫。

205 未配置更新源時預設使用公開倉庫；204 或手動配置更新源時，在「設定 → 關於 → 續演應用更新」填入 `a01284614505-web/xuyan-public`，不需要 Token。204 和 205 安裝包保持原樣，不重新簽名。詳見 [205 對應原始碼](third_party/CORRESPONDING-SOURCE-205.md)。

## 205 新增與改善

- 持久化工具資料、附件按需回讀、實測上下文預算與可選嚴格審批、即時插話、公開摘要滾動顯示、玻璃介面與 RP 美化、GitHub 裝置碼登入後選擇倉庫。
- [205 完整中英版本說明](docs/release-notes/205.md)

## 204 新增與改善

- 本機抽取式搜尋摘錄：可選 3/5/10 條，首次預覽預設最多 1000 字，可選 3000／自訂；總位元組上限可能再縮短。透過結果 ID 分頁讀取有界本機快取，無須額外 AI 呼叫。
- 送出警戒線：預計輸入超限時暫停，可僅本次移除歷史搜尋或已完成的工具呼叫與回傳、仍送出一次或取消。保留原本機紀錄；不繞過模型宣告的上下文上限，亦不把估算等同帳號額度。
- 即時文字與模型公開思考摘要逐步顯示，新增訊息於安全請求邊界讀取；專屬陪伴助手透過已授權普通對話的新事件觸發，無事件不呼叫模型。
- 實驗性持續推理、獨立 GPT-Live 前景雙工語音與 GitHub 唯讀瀏覽器授權改善；需核對相容服務，真實裝置及計費行為尚待驗證。

[204 完整版本說明](docs/release-notes/204.md) · [APK 下載](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-204-stability)

## 與 RikkaHub 原版的差異

經 2026-12-24 原始碼核對，整理出六類、46 項歷史改造與 7 項 204 增量：RP 與長篇創作、自然對話及歷史管理、可溯源記憶與筆記、主動陪伴與受控背景任務、Agent 擴充及版本分發、閱讀與玻璃介面。上游原有的多模型、Workspace、Web、MCP、Skills 等不列為續演首創。

[完整功能對照（簡體中文）](docs/feature-comparison.md) · [English](docs/feature-comparison-en.md)

詳細操作、版本變更與相容範圍請參考 [簡體中文完整說明](README.md) 或 [English](README_EN.md)。

原始上游與各組件作者的權利及聲明保留。本專案依 [AGPL-3.0](LICENSE) 發佈；修改及對應原始碼詳見 [NOTICE](NOTICE.md)。問題請回報續演而非上游，不要公開聊天、金鑰或備份；[安全及隱私說明](SECURITY.md) · [資料處理](PRIVACY.md)。
