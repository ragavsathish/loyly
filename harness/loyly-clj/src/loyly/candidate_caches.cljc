(ns loyly.candidate-caches
  "PoC port of Codex/Cursor checkCandidateCaches — sealed package-cache guard."
  (:require [clojure.string :as str]
            [loyly.platform :as plat]))

(def DISPOSABLE-CACHE-DIRS
  #{".npm-cache" ".npm" ".m2" ".uv-cache" ".cache" ".gradle" "node_modules"})

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- disposable-cache-dir? [mode name]
  (and (contains? DISPOSABLE-CACHE-DIRS name)
       (not (and (= name "node_modules") (= mode "post-gate")))))

(defn- walk-candidate-dir! [mode dir relative]
  (doseq [child (plat/list-dir dir)
          :let [name (plat/file-name child)
                path (if (str/blank? relative) name (str relative "/" name))]]
    (if (plat/directory? child)
      (do
        (check! (not (disposable-cache-dir? mode name))
                (str "candidate contains disposable package cache impl/" path) {:path path})
        (walk-candidate-dir! mode child path))
      (check! (plat/regular-file? child)
              (str "candidate contains special file impl/" path) {:path path}))))

(defn check-candidate-caches
  "Walk room/impl; throw if disposable caches found (unless post-gate node_modules)."
  [room & {:keys [mode] :or {mode "sealed"}}]
  (check! (contains? #{"sealed" "post-gate"} mode)
          (str "invalid candidate cache mode: " mode) {:mode mode})
  (let [room (str (plat/absolutize room))
        candidate (plat/path room "impl")]
    (check! (plat/directory? candidate) (str "candidate impl directory missing: " candidate))
    (walk-candidate-dir! mode candidate "")
    {"room" room "mode" mode "cacheFree" true}))
