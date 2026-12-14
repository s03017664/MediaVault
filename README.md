# MediaVault 下載王 v1.6.0

原生 Android Kotlin（Jetpack Compose + Material 3）全能多媒體與相簿／漫畫 PDF 轉換器。

## v1.6.0 更新與程式碼檢視修正
1. **多卷／多冊／分批自動合併單一 PDF**：貼入多條分卷／分冊連結或單一連結時，分批抓取後統一合成同一份 PDF（不拆成第一、第二、第三冊），完成後自動刪除暫存圖片。
2. **DMM 網頁支援與 Cookies 附帶**：`DownloadEngine` 與 `PdfAlbumEngine` 均自動附帶已匯入的 `cookies.txt` Session 標頭並識別 `DMM` 平台；若屬加密 DRM 串流閱讀器頁面，會明確提示限制原因避免誤判。
3. **縮圖視窗「過濾細縮圖」＋歷史紀錄「複製原連結」與「失敗項目」篩選**。
4. **矛盾與邊界檢查修正**：修正 `AndroidManifest.xml` 冗餘標籤與相簿過濾後 `selectedIds` 與 `displayList` 對齊問題。
