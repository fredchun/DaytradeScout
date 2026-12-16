# DayTradeScout｜當沖偵察機 R1.0 development

Independent Qt 6.8.3 / C++17 / QML Android application. Research only; no automatic orders or invented signals.

R1.0 foundation: independent schema, read-only explicitly mapped watchlist, 120-second non-reentrant scheduler, volume screening, scan audit, startup watermark and offline tests. Real quote adapters and Android cross-app file access remain unverified; no live patrol is enabled without a validated provider and trading calendar. No mock quote is displayed as live. Android overlay smoke test advanced into R1.0: Qt launcher opens a native system overlay service after user permission; compact gold border, drag/minimize/close, opacity and external app launch. It shows no invented quotes. Live scanner, DOM, evidence generation, history and settings remain pending. Android 16 behavior requires device testing.

Shared database: supply actual accessible path and four verified column/table identifiers to SharedWatchlist. Never copy or write back to the source. The DB is app-private and survives normal same-signature APK updates; uninstall/clear-data protection and external backup are not yet implemented.

CI runs desktop Qt tests and attempts ARM64 Android packaging. Permanent signing uses SCOUT_SIGNING_BUNDLE or KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS and KEY_PASSWORD. With no secrets configured, CI publishes a separately labeled test APK signed by a new temporary key per run. The private test key is not cached or committed to this public repository. Test releases are separate from permanent releases; upgrading across different certificates may require uninstalling, which removes app-private data. Use test builds only for diagnostic testing. Do not commit keys, databases, actual watchlists or evidence.

Research schema: SQL/schema_v1.sql. Further modules R1.1–R2.0 remain pending.

R1.0 icon / idle overlay revision: uses the selected gold Scout+S artwork as the Android launcher icon and a 48dp semi-transparent floating button. Starts collapsed, tap expands, drag moves, minus collapses, and the diagnostic panel returns to idle after 20 seconds without interaction. Existing expanded layout and scanner/SQL logic unchanged. Real alert-driven expansion remains pending live event integration. Temporary signing remains in effect.

Idle state indicator: dark gold off-session, muted ! when live data/calendar is unverified or stale, gold 待 for verified standby, bright gold 巡 for verified scanning, amber numeric L2 and red numeric L3 (total active count, capped 99+). Verified expiring in-process snapshots only. Live producer not yet connected. Java state tests run in CI.

Permanent signing activation check (2026-12-16): repository owner reports configuring SCOUT_SIGNING_BUNDLE. A fresh push build must verify the pinned certificate and publish the permanent release before installation. Previous temporary-signed installations cannot be updated in place across different certificates. Do not uninstall if any research data still needs preservation.
