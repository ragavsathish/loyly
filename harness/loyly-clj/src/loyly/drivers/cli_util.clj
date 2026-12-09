(ns loyly.drivers.cli-util
  "Shared CLI, process, JSON, and SQLite helpers for loyly.drivers.*."
  (:require [babashka.fs :as fs]
            [babashka.pods :as pods]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.hjson :as hjson]))

(defn nbb-cmd [repo module args]
  (let [local (fs/path repo "harness" "loyly-clj" "node_modules" ".bin" "nbb")
        nbb (cond (fs/regular-file? local) (str local)
                  (fs/which "nbb") (str (fs/which "nbb")))]
    (into (if nbb [nbb "-m" module] ["npx" "--yes" "nbb" "-m" module]) args)))

(defn die! [msg]
  (binding [*out* *err*] (println msg))
  (System/exit 2))

(defn with-cli-errors [f]
  (try
    (f)
    (catch Exception e
      (binding [*out* *err*] (println (or (ex-message e) (str e))))
      1)))

(defn require-file! [path msg]
  (when-not (and path (fs/regular-file? path)) (die! msg))
  (str (fs/absolutize path)))

(defn read-json-file [path msg]
  (hjson/read-json (slurp (require-file! path msg) :encoding "UTF-8")))

(defn emit-json! [data]
  (println (hjson/compact-json data))
  0)

(defn snake->kebab-map [m]
  (into {}
        (map (fn [[k v]]
               [(keyword (str/replace (if (keyword? k) (name k) (str k)) "_" "-")) v]))
        m))

(defn exec-checked!
  ([cmd] (exec-checked! cmd nil))
  ([cmd dir]
   (let [res @(p/process cmd (cond-> {:out :string :err :string} dir (assoc :dir dir)))]
     (when-not (zero? (:exit res))
       (throw (ex-info (str (first cmd) " failed: " (str/trim (str (:err res) " " (:out res))))
                       {:cmd cmd :exit (:exit res)})))
     (str/trim (:out res)))))

(defn write-oci-receipt! [repo cycle receipt]
  (let [oci-file (str (fs/path repo "harness" "cycles" cycle "oci.json"))]
    (hjson/spit-utf8 oci-file (str (hjson/compact-json receipt) "\n"))
    receipt))

(def ^:private sqlite-pod-fns
  (delay
    (let [pod-bin (or (some-> (fs/which "pod-babashka-go-sqlite3") str)
                      (let [local (fs/path (fs/home) ".local" "bin" "pod-babashka-go-sqlite3")]
                        (when (fs/regular-file? local) (str local))))]
      (when pod-bin
        (pods/load-pod [pod-bin])
        {:execute! (requiring-resolve 'pod.babashka.go-sqlite3/execute!)
         :query (requiring-resolve 'pod.babashka.go-sqlite3/query)}))))

(defn- pod-check-integrity! [{:keys [query]} db-path]
  (let [rows (query db-path ["PRAGMA integrity_check"])
        val0 (some-> rows first vals first)]
    (when-not (= "ok" val0)
      (throw (ex-info (str "SQLite integrity_check failed: " (pr-str rows)) {:db db-path})))))

(def ^:private TRANSCRIPTS-DDL
  "CREATE TABLE IF NOT EXISTS transcripts (
     session_id TEXT NOT NULL, role TEXT NOT NULL, harness TEXT NOT NULL,
     last_event TEXT NOT NULL, sha256 TEXT NOT NULL, line_count INTEGER NOT NULL,
     byte_size INTEGER NOT NULL, captured_at TEXT NOT NULL, transcript_jsonl TEXT NOT NULL,
     PRIMARY KEY (session_id, role))")

(def ^:private CAPTURE-EVENTS-DDL
  "CREATE TABLE IF NOT EXISTS capture_events (
     id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, role TEXT NOT NULL,
     harness TEXT NOT NULL, event TEXT NOT NULL, sha256 TEXT NOT NULL,
     line_count INTEGER NOT NULL, captured_at TEXT NOT NULL)")

(def ^:private UPSERT-TRANSCRIPT-SQL
  "INSERT INTO transcripts(session_id,role,harness,last_event,sha256,line_count,byte_size,captured_at,transcript_jsonl)
   VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(session_id,role) DO UPDATE SET
   harness=excluded.harness, last_event=excluded.last_event, sha256=excluded.sha256,
   line_count=excluded.line_count, byte_size=excluded.byte_size,
   captured_at=excluded.captured_at, transcript_jsonl=excluded.transcript_jsonl")

(def ^:private INSERT-CAPTURE-EVENT-SQL
  "INSERT INTO capture_events(session_id,role,harness,event,sha256,line_count,captured_at)
   VALUES(?,?,?,?,?,?,?)")

(defn- pod-capture-transcript! [{:keys [execute!]} args]
  (let [[db-path sid role harness ev sha lines bytes at tx-file] args
        body (slurp tx-file :encoding "UTF-8")
        line-n (Long/parseLong (str lines))
        byte-n (Long/parseLong (str bytes))]
    (execute! db-path ["PRAGMA journal_mode=WAL"])
    (execute! db-path ["PRAGMA busy_timeout=5000"])
    (execute! db-path [TRANSCRIPTS-DDL])
    (execute! db-path [CAPTURE-EVENTS-DDL])
    (execute! db-path [UPSERT-TRANSCRIPT-SQL sid role harness ev sha line-n byte-n at body])
    (execute! db-path [INSERT-CAPTURE-EVENT-SQL sid role harness ev sha line-n at])))

(defn- pod-vacuum! [{:keys [execute!] :as pod} [src dst]]
  (pod-check-integrity! pod src)
  (execute! src ["VACUUM INTO ?" dst])
  (pod-check-integrity! pod dst))

(defn exec-sqlite-cljs! [repo action & args]
  (if-let [pod @sqlite-pod-fns]
    (case action
      "vacuum" (pod-vacuum! pod args)
      "capture" (pod-capture-transcript! pod args))
    (exec-checked! (nbb-cmd repo "loyly.node.sqlite" (into [action] args))
                   (str (fs/path repo "harness" "loyly-clj")))))
