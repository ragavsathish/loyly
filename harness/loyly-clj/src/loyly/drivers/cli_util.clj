(ns loyly.drivers.cli-util
  "Minimal pure-Babashka CLI and JSON helpers for Löyly Core."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.hjson :as hjson]))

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
