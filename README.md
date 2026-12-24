## R7.4.3 自適應並行巡邏（2026-12-24）
- Android 既有唯一巡邏引擎採兩個可調工作池：拐點4/6/8、攻擊4/6；獨立總控制與15秒攻擊排程保留。原有入池上限8檔、120秒巡邏、105/110秒截止、拐點/雙拐點、五檔、成交證據與SQL不變。無額外行情請求。
- 每組十個有效負荷觀察比較工作量、平均耗時/尾端耗時及有效資料覆蓋；工作量不相近、覆蓋下降或沒有明顯速度提升便回退。連續三個低覆蓋觀察自動退至4。低負荷不擴張；同一股票仍由既有 lease/攻擊池防重。僅保存接受的配置，依自選群組與行情來源儲存在本機。
- ScoutPerf Log 保存攻擊排隊、完成耗時、實際啟動間隔、報價時間差及有效性；巡邏 audit 新增 adaptive_performance JSON（不遷移 schema），記錄兩池配置、耗時、工作量、資料覆蓋、精查逾時。攻擊覆蓋為報價新鮮度，不等於攻擊確認率；樣本量不足不宣稱最佳。
- 本版只改調度及觀測；未新增逐來源限流、未變動策略、畫面、簽章或大富貴。自適應規則為待實機校準的保守門檻。CI/實際手機網路測速仍須驗證。

## R7.4.2 大富貴母池條件完整移植（2026-12-23）
- 直接依大富貴 R9.4.4 src/pool.h / qml/PoolRulesEditor.qml：啟用組各自 AND，組間 OR；具命名、組合另存覆寫／刪除、條件新增／複製／刪除、振幅獨立勾選、正負漲跌欄位。修改後自動儲存。共用100–600元／5000張／振幅4%（啟用）／-10～+10%。保留R7.4.1既有手動設定，雙向幅度遷移成正負兩組；原自動量0遷移為當時有效門檻（非交易時1000張）。
- 初篩用大富貴官方 MIS 批次請求模式，最多30檔一組；核對市場／代號／當日／時間／價格／累計量，缺漏再試 Yahoo；官方盤中價格不得作為Yahoo五檔與新成交證據。Yahoo 逐檔精查使用大富貴現行裸代號路徑，核對市場與同來源時間。來源待核不算不符合。
- 狀態分列報價有效、初篩符合、不符、待核、攻擊層；全待核時保留待核清單與原因。初篩後即顯示候選，精查更新其狀態。初篩不使用巡邏重啟 watermark；拐點仍須是新完成K棒，新成交核驗仍須原有 watermark，不得放寬。雙拐點與實際可成交價差、2倍五檔、三筆兩次同方向全部保留。
- 保留既有簽章、共用自選股及歷史SQL；未修改大富貴專案。批次來源及實機UI須現場驗收。

## R7.4.1 可調巡邏標的過濾
- 齒輪新增可調價格上下限、當日累計成交張數、振幅下限、漲跌幅（雙向絕對幅度或正負區間）。依使用者 2026-12-23 11:43 提供的大富貴 R9.4.4 實機共用設定：預設價格100–600元、成交5000張以上、振幅4%以上且啟用、漲跌-10～+10%。可按「大富貴共用」恢復此預設；另外可填入大富貴雷達參考條件20–500元、0.5–7.5%絕對幅度、振幅1.5%、分時成交量。所有數值可打字；張數可±500；張數0沿用開盤5分鐘1000、其後3000張，振幅0關閉，價格上限0不限。振幅以同頁已核實最高、最低與昨收計算，缺資料不可當已達標。儲存後停止舊巡邏並重新執行同一自選組；不刪除股票或歷史證據。
- 用帶交易日的即時現價／昨收計算漲跌幅，必須通過全部啟用條件才抓取1分K與入攻擊池；15秒動態核驗也重新檢查，不合格即退出。過濾不決定多空方向，不降低雙拐點、五檔、價差或成交證據確認門檻。
- 主畫面顯示本輪有效報價、符合數與精查清單；未知／過期報價或不符條件只存稽核，不列入標的追蹤。已結束的歷史確認仍可在盤後複盤查閱。儲存配置於既有 app 私用偏好，無 SQL 遷移或簽章更改。
 
## R7.4.0 雙拐點攻擊核驗（2026-12-23）
- 五檔小計至少2倍（保留原絕對量下限）；掛單不決定多空。五檔不得單獨入攻擊池。
- 兩個相鄰有效反向拐點均須達既有ATR正規化30°門檻；用已完成1分K、保留前/後角度、時間、價格與速度。缺資料不跨越；暫定兩點間距2–30分鐘、目前拐點確認後120秒內、當前每分鐘反轉幅度至少等於前波平均速度。
- 用前一反向拐點價位當保守的第一參考目標，依現價與不利執行側核算剩餘毛價差，原2百分點下限改為同時要求真實局部空間及原漲跌幅限制空間。此為估計、非成交承諾；費用未加入，參數待歷史驗證。
- 入池、三筆成交後確認皆核驗上述條件；確認後原撤銷/期限仍有效，剩餘局部空間不足也撤銷。歷史保留，新增JSON證據（無SQL遷移），簽章與大富貴介面不變。

## R7.3 單一主畫面
- 移除舊 Java 展開式浮窗及其重複清單，桌面僅保留可拖移小雷達；點擊返回唯一 QML 主畫面。確認訊號只更新紅色角標，不再自動展開舊畫面。原有停機確認、歷史驗證及共用快照保留，透明度移至齒輪。版本與策略不變。

## R7.3 同版 UI 整合
- 主 QML 巡邏頁直接啟動既有唯一背景服務，設定藏於齒輪，前景主頁不重疊浮窗；退到其他 App 保留小雷達。兩端共享唯讀記憶體快照，不另發行情請求。
- 頂部改為加權／櫃買行情、已完成5分節點漲跌及可得成交額；去除母池統計與排序控制。單一可滑動清單，追蹤及今日確認分區，主頁固定板塊分組與組內次數排序。原有選取、雙擊確認、價格、時間、角度、成交量、確認次數、看圖／三竹保留。
- 板塊讀本地 CapitalRada_Handoff.json 合格第一龍頭板塊（多重歸屬優先非官方、字典序），否則讀共用 SQLite stocks.industry。今日偵察次數由既有 SEED 審計去重恢復，新入池才加一；舊版少數已寫 SEED 但取消入池情況不能事後辨別。
- 策略、版本名、versionCode、簽章不變。安卓 UI 尚須實機核對。

## R7.3 同版證據口徑與追蹤顯示修正
- 保留 app 7.3.0/code104 與簽章、策略參數；新增獨立追蹤中清單（中文股名、待核階段、剩餘秒數），不觸發浮警，紅色角標只計有效確認。
- 大盤 context(420s) / newAlert(120s) 分離，節點、年齡、理由及背景異常清單；TURN angle_sign/turn_angle/研究方向與 market_direction/確認方向分離。
- 診斷缺分鐘及未核量時間、完整率、ATR窗口、BB20成熟/斜率成熟/觸發條件、研究權重覆蓋率；不補造K線、不降低量核驗。新增 turn_relations 附加表標記相鄰反向震盪與同節點相反拐角衝突，原始事件不更新；同輪分組計數。確認統計僅採今日 ATTACK_CONFIRMED 且有真實基準價與完整目標K線，未保存核實行情列待核。

## R7.3 攻擊觀察與確認分離
- 未確認候選保留至180秒總期限；WAIT、未增量及量增價平不提前退出，已確認警報仍須45秒內有方向性價格進展。TTL 不無限延長。退出保存最後待核階段；反向核實成交撤銷，空間不足另列。不可把資料待核當成量竭。
- 分鐘級報價允許跨分鐘，保留日期、30秒成交時效、25秒 receipt 時效、成交不得晚於本次 receipt、不得早於入池或重複。容許前次 receipt 前最多30秒來源延遲，但須有新累計量及遞增真實成交時間。成交價等於報價、位於有效最佳買賣區間或相差一個合法跳動；不是用掛單或累計量代替成交。
- 同一輪保存全部新拐點，只以最新新拐點入池。三筆核實成交、兩段同向、完成1分K結構及量、成交量門檻、2pp空間不變。未要求兩根K均在入池後才形成；180秒觀察期足以容納兩個後續分鐘節點但不保證網路及資料及時。
- 量增及新核實成交刷新候選進展證據；已確認警報僅同向價格移動刷新45秒期限。五檔不投方向票。App 7.3.0 / code104，簽章與下載入口、歷史及 schema 不變。

## R7.2.1 版本顯示
啟動器與 Android 套件使用 CMake PROJECT_VERSION，歷史頁讀取套件 versionName，CI 核對 APK versionName 並同步 build-info 與發布標題。固定下載檔名、發布 tag、套件 ID 與簽章保留，versionCode 由102增至103。策略版本及證據資料庫不變。後續更新需同步遞增 PROJECT_VERSION 與 versionCode。

# DayTradeScout｜當沖偵察機 R1.0 development

## R7.2 股名顯示修正
- 歷史下拉選單、金色個股標題、方向詳情、巡邏紀錄及 CSV 顯示中文股名。優先使用事件凍結股名，舊紀錄不足時唯讀查大富貴 stocks，查無時顯示股名待核，不增加網路請求。新巡邏證據附 stock_name。ATTACK 顯示種子拐角及確認時間分離；舊 ATTACK 缺 pivot_ts 時用同股種子事件唯讀核對，無證據顯示待核（不再把 Unix 0 顯示為 08:00），五檔種子標明五檔入池。成交基準價使用 reference_price_ts。策略、行情解析、資料庫結構與簽章不動。

## R7.2 資料核驗（12/18 盤中實測修正）
- 分鐘級 Yahoo 報價不是 :00 秒成交。ATTACK 使用報價時間精度、前後 receipt、累計量增量及真實成交秒數；只選本次 receipt 之前最後一筆成交，並核對價格，不從過去任意挑吻合成交、不用 receipt 假造交易時間。30秒成交時效、25秒 receipt 時效、45秒進展、180秒總期限不改。
- Msg46 無日期欄位；仍維持原有價格／數量驗證門檻。失敗時保存封包頭尾原始 hex、解壓長度、record size、前10根 OHLC、三種五秒桶比對明細（缺桶、價格、數量）。未取得實機原始 payload 前不猜測欄位或放寬核合。
- 五檔價差以整數分換算，保留跨跳動級距實際價差；分開顯示 ATTACK_EXIT，保存失敗原因及大盤來源錯誤。策略方向、來源、SQLite schema、簽章不變。
- 本修訂僅改善資料對齊及可診斷性，是否恢復所有 Msg46 標的與實際 ATTACK 確認仍須真實盤中驗證。

## R7.1 調度稽核（R7 策略不重寫）
- Qt C++ ScoutEngine 是未接手機巡邏的純 TURN 粗篩與調度基礎；Android 由 ScoutPatrol.java 單一即時引擎執行 TURN/ATTACK。不得再造第二套 ATTACK。
- C++ 必須提供經核實交易日期；09:00 至 13:30 前、週一至週五才允許啟動/掃描。120秒調度、105秒 watchdog；每次 begin 產生唯一 generation，finish/isCurrent 必須帶 token。stop/timeout 撤銷 token 並要求外部 worker 取消；外部未來接入時必須在寫入前核驗 token，不得任由舊工作覆蓋新資料。
- TURN quote 120秒、完成1分K 120秒、大盤5分節點420秒、ATTACK 報價及成交30秒並與日期/價格核合。NORMAL 永遠 alert_allowed=false；最近成交暫停保留低優先候選，不永久排除。
- Java 每輪 lease 與110秒 watchdog，取消並 interrupt；等待單一 controller 真正退出才開新一輪；舊 worker 不得發布/入池/新增 TURN，股票工作占用以 lease 所有權解除。HTTP 讀取有期限及中斷檢查，不修改 Msg46 解碼。ATTACK 45秒無進展/180秒總時限仍有效，午12:00後只凍結研究證據，不浮警；13:30後不查盤中五檔。Android 尚無獨立交易所休市日曆，先以時段與當日已核對行情/成交防止舊資料提示；平日休市仍可能嘗試詢價。
- SQL schema、固定簽章、包名、原始證據不變。新護欄需CI與手機實測；watchdog不是強制終止任意阻塞的OS呼叫。

## MSO-V R7 方向稽核修正（基於 R6 f210b98）
- TURN 120秒保存拐點；ATTACK 15秒目標週期（最多8檔、4工作執行緒，實際網路延遲可能更長）。三筆不同時間成交、累計量增加、價格兩段同向與完整1分K結構才提示；逆轉、退熱或逾期撤銷。新事件不再用角度正負當方向。
- 交易時段保留完整五檔，極端失衡只提升偵察。背離、價位移動及成交停滯供研究，不假裝辨識撤單或主動買賣方。
- 早盤至少兩根完整1分K，以已知當日真實波幅及跳動單位作暫定尺度；BB缺K重置。原30度及2pp門檻暫留。盤中仍用PChome Msg46 OHLC、Yahoo成交明細/報價/五檔、MIS大盤。
- 每次進入、盤中五檔及成交取樣均單獨保存於既有巡邏稽核表，包含未核合與退出；新增近期成交速度，不冒充歷史同時段基準。舊證據不可改寫；TURN與ATTACK分開，固定3/5/10/15/20/30分鐘以首個達標完整收盤核驗，使用凍結確認成交價。盤中同日核驗不自動回退Yahoo 1分K。
- SQL schema、包名、簽章、Msg46解碼不變。門檻與狀態仍需CI、實機及歷史驗證；不宣稱已證實勝率。

## MSO-V R6 策略憲章（2026-12-17 確認，以下為舊版紀錄）

MSO-V R6 策略憲章｜2026-12-17 使用者確認
1. 拐角是偵察起點，不直接等同多空方向；維持原有 30° 偵察門檻。
2. 布林三軌是趨勢結構的主要依據；中軌看方向、上下軌與寬度看擴張/衰竭，
   %B 看價格位置。BB20 與三分鐘斜率必須使用連續已完成 K 棒；不足即待核。
3. 大盤方向與同時間 RS 背離用於相對強弱判讀，不將大盤上漲直接視為個股偏多。
4. 大盤成交額與個股已核實成交量是動能佐證，不等於資金淨流向；
   五檔失衡只供提前偵察，剩餘空間至少 2 個百分點，無量/無肉/無動/過時不追。
5. 資料不足或互相矛盾就待核；不補造、不使用未完成 K 棒、不偷看未來。
6. 原始預估永久保留；新研究方向獨立凍結，以其後 5/10/20 分鐘的完整 K 棒驗證。

拐角負責偵察，結構決定方向，歷史驗證成敗。
架構固定、數據驗證、策略演進。初始權重與門檻不是已驗證最佳參數，
必須累積成功與失敗樣本後才可調整；不得因單一案例任意提高門檻或覆寫歷史。
現階段 SHADOW_ONLY：不更改原警報條件、資料引擎、SQLite、簽章，不自動下單。

現行基準：官方 MIS 上市/上櫃 5 分節點及成交額、個股 1 分K、同步圖表手勢、原始 TURN 證據與平行研究方向。浮窗同時顯示原預估及研究方向；歷史頁長按資訊查看三軌斜率、斜率變化、RS、量額與 5/10/20 分鐘比較。前日回放仍使用 Yahoo 歷史查詢。第41次編譯已成功，後續版本須另驗證。下方較早開發記錄僅供追溯，不代表現行功能狀態。

## 早期開發紀錄

Independent Qt 6.8.3 / C++17 / QML Android application. Research only; no automatic orders or invented signals.

R1.0 foundation: independent schema, read-only explicitly mapped watchlist, 120-second non-reentrant scheduler, volume screening, scan audit, startup watermark and offline tests. Real quote adapters and Android cross-app file access remain unverified; no live patrol is enabled without a validated provider and trading calendar. No mock quote is displayed as live. Android overlay smoke test advanced into R1.0: Qt launcher opens a native system overlay service after user permission; compact gold border, drag/minimize/close, opacity and external app launch. It shows no invented quotes. Live scanner, DOM, evidence generation, history and settings remain pending. Android 16 behavior requires device testing.

Shared database: supply actual accessible path and four verified column/table identifiers to SharedWatchlist. Never copy or write back to the source. The DB is app-private and survives normal same-signature APK updates; uninstall/clear-data protection and external backup are not yet implemented.

CI runs desktop Qt tests and attempts ARM64 Android packaging. Permanent signing uses SCOUT_SIGNING_BUNDLE or KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS and KEY_PASSWORD. With no secrets configured, CI publishes a separately labeled test APK signed by a new temporary key per run. The private test key is not cached or committed to this public repository. Test releases are separate from permanent releases; upgrading across different certificates may require uninstalling, which removes app-private data. Use test builds only for diagnostic testing. Do not commit keys, databases, actual watchlists or evidence.

Research schema: SQL/schema_v1.sql. Further modules R1.1–R2.0 remain pending.

R1.0 icon / idle overlay revision: uses the selected gold Scout+S artwork as the Android launcher icon and a 48dp semi-transparent floating button. Starts collapsed, tap expands, drag moves, minus collapses, and the diagnostic panel returns to idle after 20 seconds without interaction. Existing expanded layout and scanner/SQL logic unchanged. Real alert-driven expansion remains pending live event integration. Temporary signing remains in effect.

Idle state indicator: dark gold off-session, muted ! when live data/calendar is unverified or stale, gold 待 for verified standby, bright gold 巡 for verified scanning, amber numeric L2 and red numeric L3 (total active count, capped 99+). Verified expiring in-process snapshots only. Live producer not yet connected. Java state tests run in CI.

Permanent signing activation check (2026-12-16): repository owner reports configuring SCOUT_SIGNING_BUNDLE. A fresh push build must verify the pinned certificate and publish the permanent release before installation. Previous temporary-signed installations cannot be updated in place across different certificates. Do not uninstall if any research data still needs preservation.
