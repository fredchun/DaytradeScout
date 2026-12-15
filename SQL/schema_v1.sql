-- DayTradeScout V1.0: NEW, independent research database only.
-- Never execute on the existing shared watchlist database.
-- UTC epoch milliseconds; session_date is Asia/Taipei YYYY-MM-DD.
-- All volume fields are lots, price values TWD, returns/space percentage points.
PRAGMA foreign_keys = ON;
PRAGMA journal_mode = WAL;
PRAGMA busy_timeout = 3000;
BEGIN;
CREATE TABLE IF NOT EXISTS schema_meta (
  key TEXT PRIMARY KEY, value TEXT NOT NULL
);
INSERT OR IGNORE INTO schema_meta VALUES ('schema_version','1');
CREATE TABLE IF NOT EXISTS strategy_versions (
  version_id INTEGER PRIMARY KEY,
  created_ms INTEGER NOT NULL,
  label TEXT NOT NULL UNIQUE,
  config_json TEXT NOT NULL CHECK(json_valid(config_json)),
  status TEXT NOT NULL CHECK(status IN ('RESEARCH','VALIDATED')),
  notes TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS scan_runs (
  scan_id INTEGER PRIMARY KEY,
  session_date TEXT NOT NULL,
  started_ms INTEGER NOT NULL,
  finished_ms INTEGER,
  version_id INTEGER NOT NULL REFERENCES strategy_versions,
  mode TEXT NOT NULL CHECK(mode IN ('LIVE','REPLAY','SIM')),
  watchlist_revision TEXT,
  status TEXT NOT NULL CHECK(status IN ('RUNNING','OK','PARTIAL','FAILED','SKIPPED')),
  note TEXT
);
-- Frozen membership/quote observation, not another editable watchlist.
CREATE TABLE IF NOT EXISTS scan_decisions (
  scan_id INTEGER NOT NULL REFERENCES scan_runs,
  market TEXT NOT NULL CHECK(market IN ('TWSE','TPEX')),
  symbol TEXT NOT NULL,
  name_at_scan TEXT NOT NULL,
  observed_ms INTEGER,
  received_ms INTEGER,
  price REAL,
  cumulative_lots INTEGER CHECK(cumulative_lots>=0),
  minimum_lots INTEGER NOT NULL CHECK(minimum_lots>=0),
  buy_depth_lots INTEGER CHECK(buy_depth_lots>=0),
  sell_depth_lots INTEGER CHECK(sell_depth_lots>=0),
  long_room_pp REAL,
  short_room_pp REAL,
  route TEXT NOT NULL CHECK(route IN ('NORMAL','DOM_WATCH','EXCLUDED','UNAVAILABLE')),
  reason_json TEXT NOT NULL CHECK(json_valid(reason_json)),
  PRIMARY KEY(scan_id,market,symbol)
);
CREATE TABLE IF NOT EXISTS market_snapshots (
  market_snapshot_id INTEGER PRIMARY KEY,
  scan_id INTEGER NOT NULL REFERENCES scan_runs,
  market TEXT NOT NULL CHECK(market IN ('TWSE','TPEX')),
  observed_ms INTEGER NOT NULL,
  received_ms INTEGER NOT NULL CHECK(received_ms>=observed_ms),
  previous_day_pp REAL, gap_pp REAL, intraday_pp REAL, today_pp REAL,
  breadth REAL, acceleration REAL, msi REAL, delta_msi REAL,
  msi_model TEXT, input_mask INTEGER,
  prior_segment_pp REAL, current_segment_pp REAL, angle_delta_deg REAL,
  pivot_ms INTEGER, confirmed_ms INTEGER,
  source TEXT NOT NULL, quality TEXT NOT NULL,
  CHECK(confirmed_ms IS NULL OR confirmed_ms<=observed_ms),
  CHECK(pivot_ms IS NULL OR confirmed_ms IS NULL OR pivot_ms<=confirmed_ms)
);
CREATE TABLE IF NOT EXISTS scout_events (
  event_id TEXT PRIMARY KEY,
  scan_id INTEGER NOT NULL REFERENCES scan_runs,
  session_date TEXT NOT NULL,
  market TEXT NOT NULL CHECK(market IN ('TWSE','TPEX')),
  symbol TEXT NOT NULL, name_at_event TEXT NOT NULL,
  direction INTEGER NOT NULL CHECK(direction IN (-1,0,1)),
  detected_ms INTEGER NOT NULL,
  version_id INTEGER NOT NULL REFERENCES strategy_versions,
  mode TEXT NOT NULL CHECK(mode IN ('LIVE','REPLAY','SIM')),
  dedupe_key TEXT NOT NULL UNIQUE
);
-- Insert a new row at every material state change. No UPDATE of old evidence.
CREATE TABLE IF NOT EXISTS event_transitions (
  transition_id INTEGER PRIMARY KEY,
  event_id TEXT NOT NULL REFERENCES scout_events,
  sequence INTEGER NOT NULL CHECK(sequence>=1),
  scan_id INTEGER NOT NULL REFERENCES scan_runs,
  market_snapshot_id INTEGER REFERENCES market_snapshots,
  state TEXT NOT NULL CHECK(state IN ('WATCH','L2','L3','DECAY','INVALID','EXPIRED')),
  route TEXT NOT NULL CHECK(route IN ('NORMAL','DOM_WATCH')),
  signal_type TEXT NOT NULL,
  pivot_ms INTEGER,
  confirmed_ms INTEGER,
  cutoff_ms INTEGER NOT NULL,
  detected_ms INTEGER NOT NULL CHECK(detected_ms>=cutoff_ms),
  expires_ms INTEGER,
  price REAL CHECK(price>0), reference_price REAL CHECK(reference_price>0),
  upper_limit REAL, lower_limit REAL,
  cumulative_lots INTEGER CHECK(cumulative_lots>=0),
  window_lots INTEGER CHECK(window_lots>=0), previous_window_lots INTEGER CHECK(previous_window_lots>=0),
  window_minutes INTEGER CHECK(window_minutes BETWEEN 1 AND 5),
  volume_ratio REAL CHECK(volume_ratio>=0),
  active_buy_lots INTEGER CHECK(active_buy_lots>=0),
  active_sell_lots INTEGER CHECK(active_sell_lots>=0),
  unclassified_lots INTEGER CHECK(unclassified_lots>=0),
  bid5_lots INTEGER CHECK(bid5_lots>=0), ask5_lots INTEGER CHECK(ask5_lots>=0),
  obi_pct REAL CHECK(obi_pct BETWEEN -100 AND 100),
  rs_pp REAL, delta_rs5_pp REAL, atr REAL CHECK(atr>0), move1_atr REAL, move3_atr REAL,
  bb_upper REAL, bb_mid REAL, bb_lower REAL,
  long_room_pp REAL, short_room_pp REAL,
  reasons_json TEXT NOT NULL CHECK(json_valid(reasons_json)),
  quality_json TEXT NOT NULL CHECK(json_valid(quality_json)),
  UNIQUE(event_id,sequence),
  CHECK(confirmed_ms IS NULL OR confirmed_ms<=cutoff_ms),
  CHECK(pivot_ms IS NULL OR confirmed_ms IS NULL OR pivot_ms<=confirmed_ms),
  CHECK(expires_ms IS NULL OR expires_ms>=detected_ms)
);
-- Self-contained frozen observations. Data only available by cutoff/detection.
CREATE TABLE IF NOT EXISTS evidence_packets (
  transition_id INTEGER PRIMARY KEY REFERENCES event_transitions,
  payload_json TEXT NOT NULL CHECK(json_valid(payload_json)),
  payload_sha256 TEXT NOT NULL CHECK(length(payload_sha256)=64),
  created_ms INTEGER NOT NULL
);
-- Renderer may be retried; successful image is inserted once, never overwritten.
CREATE TABLE IF NOT EXISTS evidence_images (
  transition_id INTEGER PRIMARY KEY REFERENCES evidence_packets,
  relative_path TEXT NOT NULL UNIQUE,
  image_sha256 TEXT NOT NULL CHECK(length(image_sha256)=64),
  rendered_ms INTEGER NOT NULL,
  renderer_version TEXT NOT NULL
);
-- Future research data is separate, anchored to EACH actual warning stage.
CREATE TABLE IF NOT EXISTS event_followups (
  transition_id INTEGER NOT NULL REFERENCES event_transitions,
  horizon_min INTEGER NOT NULL CHECK(horizon_min IN (1,3,5,10,15,30)),
  target_ms INTEGER NOT NULL,
  observed_ms INTEGER,
  recorded_ms INTEGER NOT NULL,
  status TEXT NOT NULL CHECK(status IN ('OK','MISSING','SESSION_END')),
  price REAL, directional_return_pct REAL, mfe_pct REAL CHECK(mfe_pct>=0),
  mae_pct REAL CHECK(mae_pct>=0), pullback_pct REAL CHECK(pullback_pct>=0),
  methodology TEXT NOT NULL,
  PRIMARY KEY(transition_id,horizon_min)
);
CREATE TABLE IF NOT EXISTS scout_settings (key TEXT PRIMARY KEY, value_json TEXT NOT NULL CHECK(json_valid(value_json)));
CREATE INDEX IF NOT EXISTS idx_scan_date ON scan_runs(session_date,started_ms);
CREATE INDEX IF NOT EXISTS idx_event_date_symbol ON scout_events(session_date,market,symbol,detected_ms);
CREATE INDEX IF NOT EXISTS idx_transition_time ON event_transitions(detected_ms);
CREATE VIEW IF NOT EXISTS latest_event_state AS
SELECT e.session_date,e.market,e.symbol,e.name_at_event,e.direction,e.mode,t.*
FROM scout_events e JOIN event_transitions t ON e.event_id=t.event_id
WHERE t.sequence=(SELECT MAX(x.sequence) FROM event_transitions x WHERE x.event_id=e.event_id);
-- Database-level protection against accidental edits; not a cryptographic trust service.
CREATE TRIGGER IF NOT EXISTS immutable_strategy_update BEFORE UPDATE ON strategy_versions BEGIN SELECT RAISE(ABORT,'append strategy version'); END;
CREATE TRIGGER IF NOT EXISTS immutable_strategy_delete BEFORE DELETE ON strategy_versions BEGIN SELECT RAISE(ABORT,'retain strategy version'); END;
CREATE TRIGGER IF NOT EXISTS immutable_event_update BEFORE UPDATE ON scout_events BEGIN SELECT RAISE(ABORT,'immutable event'); END;
CREATE TRIGGER IF NOT EXISTS immutable_event_delete BEFORE DELETE ON scout_events BEGIN SELECT RAISE(ABORT,'immutable event'); END;
CREATE TRIGGER IF NOT EXISTS immutable_transition_update BEFORE UPDATE ON event_transitions BEGIN SELECT RAISE(ABORT,'append transition'); END;
CREATE TRIGGER IF NOT EXISTS immutable_transition_delete BEFORE DELETE ON event_transitions BEGIN SELECT RAISE(ABORT,'retain transition'); END;
CREATE TRIGGER IF NOT EXISTS immutable_packet_update BEFORE UPDATE ON evidence_packets BEGIN SELECT RAISE(ABORT,'immutable evidence'); END;
CREATE TRIGGER IF NOT EXISTS immutable_packet_delete BEFORE DELETE ON evidence_packets BEGIN SELECT RAISE(ABORT,'retain evidence'); END;
CREATE TRIGGER IF NOT EXISTS immutable_image_update BEFORE UPDATE ON evidence_images BEGIN SELECT RAISE(ABORT,'immutable image'); END;
CREATE TRIGGER IF NOT EXISTS immutable_image_delete BEFORE DELETE ON evidence_images BEGIN SELECT RAISE(ABORT,'retain image'); END;
INSERT OR IGNORE INTO scout_settings VALUES ('scan_interval_seconds','120'),('float_opacity','0.75'),('alert_ttl_seconds','300');
COMMIT;
