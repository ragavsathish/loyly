(ns loyly.runtime-profile-evidence
  "PoC port of harness/pi-durable/runtime-profile-evidence.mjs checks used by
  panel-runtime workers."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- profile-attachment? [a]
  (or (str/includes? (str (get a "name")) "profile")
      (str/ends-with? (str (get a "source")) ".profile.json")))

(defn- probe-matches? [body probe]
  (or (nil? probe)
      (= (get body "probe") probe)
      (= (get-in body ["probe" "id"]) (get probe "id"))))

(defn verify-runtime-profile-evidence
  "Ensure a panel-runtime worker wrote a coherent profile attachment."
  [{:keys [dir result candidate-sha256 probe]}]
  (check! (and (map? result) (vector? (get result "attachments")))
          "runtime profile needs an Allure result with attachments")
  (let [profile (some #(when (profile-attachment? %) %) (get result "attachments"))]
    (check! (some? profile) "runtime profile evidence attachment missing")
    (let [path (plat/path dir (get profile "source"))]
      (check! (plat/regular-file? path) "runtime profile bytes missing" {:path (str path)})
      (let [body (hjson/read-json (plat/read-text path))]
        (check! (or (nil? candidate-sha256) (= (get body "candidate_sha256") candidate-sha256))
                "runtime profile candidate digest differs")
        (check! (probe-matches? body probe)
                "runtime profile probe differs from panel plan")
        body))))
