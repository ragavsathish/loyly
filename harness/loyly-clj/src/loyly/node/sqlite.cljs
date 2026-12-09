(ns loyly.node.sqlite
  "Native Node 22 node:sqlite CLI module for vacuum snapshots and transcript capture (.cljs).
  Replaces inline JS SQLite strings in loyly.drivers with parameterized SQL calls."
  (:require ["node:fs" :as fs]
            ["node:sqlite" :as sqlite]))

(defn- assert-integrity-ok! [db]
  (let [ic (.get (.prepare db "PRAGMA integrity_check"))]
    (when-not (and ic (= "ok" (first (js/Object.values ic))))
      (throw (js/Error. (str "integrity_check failed: " (js/JSON.stringify ic)))))))

(defn- open-checked-readonly [p]
  (let [DatabaseSync (.-DatabaseSync sqlite)
        db (DatabaseSync. p #js {:readOnly true})]
    (try
      (assert-integrity-ok! db)
      db
      (catch :default e
        (.close db)
        (throw e)))))

(defn vacuum-into!
  "Verify source SQLite integrity, VACUUM INTO dst via bound parameter, and verify dst."
  [src dst]
  (let [db (open-checked-readonly src)]
    (try
      (.run (.prepare db "VACUUM INTO ?") dst)
      (finally
        (.close db))))
  (.close (open-checked-readonly dst)))

(def ^:private capture-schema-sql
  (str "PRAGMA journal_mode=WAL; PRAGMA busy_timeout=5000;"
       "CREATE TABLE IF NOT EXISTS transcripts ("
       "  session_id TEXT NOT NULL, role TEXT NOT NULL, harness TEXT NOT NULL,"
       "  last_event TEXT NOT NULL, sha256 TEXT NOT NULL, line_count INTEGER NOT NULL,"
       "  byte_size INTEGER NOT NULL, captured_at TEXT NOT NULL, transcript_jsonl TEXT NOT NULL,"
       "  PRIMARY KEY (session_id, role));"
       "CREATE TABLE IF NOT EXISTS capture_events ("
       "  id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, role TEXT NOT NULL,"
       "  harness TEXT NOT NULL, event TEXT NOT NULL, sha256 TEXT NOT NULL,"
       "  line_count INTEGER NOT NULL, captured_at TEXT NOT NULL);"))

(def ^:private upsert-transcript-sql
  (str "INSERT INTO transcripts(session_id,role,harness,last_event,sha256,line_count,byte_size,captured_at,transcript_jsonl) "
       "VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(session_id,role) DO UPDATE SET "
       "harness=excluded.harness, last_event=excluded.last_event, sha256=excluded.sha256, "
       "line_count=excluded.line_count, byte_size=excluded.byte_size, "
       "captured_at=excluded.captured_at, transcript_jsonl=excluded.transcript_jsonl"))

(def ^:private insert-capture-event-sql
  "INSERT INTO capture_events(session_id,role,harness,event,sha256,line_count,captured_at) VALUES(?,?,?,?,?,?,?)")

(defn capture-transcript!
  "Upsert redacted transcript text and append capture audit row in SQLite WAL database."
  [{:keys [db-path sid role harness ev sha lines bytes at tx-file]}]
  (let [DatabaseSync (.-DatabaseSync sqlite)
        body (.readFileSync fs tx-file "utf8")
        db (DatabaseSync. db-path)]
    (try
      (.exec db capture-schema-sql)
      (.run (.prepare db upsert-transcript-sql)
            sid role harness ev sha (js/Number lines) (js/Number bytes) at body)
      (.run (.prepare db insert-capture-event-sql)
            sid role harness ev sha (js/Number lines) at)
      (finally
        (.close db)))))

(defn- run-vacuum-cmd! [args]
  (let [[src dst] args]
    (when-not (and src dst)
      (throw (js/Error. "usage: loyly.node.sqlite vacuum <src> <dst>")))
    (vacuum-into! src dst)))

(defn- run-capture-cmd! [args]
  (when-not (= 10 (count args))
    (throw (js/Error. "usage: loyly.node.sqlite capture <db> <sid> <role> <harness> <ev> <sha> <lines> <bytes> <at> <tx-file>")))
  (let [[db-path sid role harness ev sha lines bytes at tx-file] args]
    (capture-transcript! {:db-path db-path :sid sid :role role :harness harness :ev ev
                          :sha sha :lines lines :bytes bytes :at at :tx-file tx-file})))

(defn -main [& [cmd & args]]
  (case cmd
    "vacuum" (run-vacuum-cmd! args)
    "capture" (run-capture-cmd! args)
    (throw (js/Error. (str "unknown sqlite action: " cmd " (expected vacuum|capture)"))))
  nil)
