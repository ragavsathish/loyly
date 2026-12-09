(ns loyly.panel.protocol
  "Specialist protocol race panel worker: runs 100 overlapping two-household
  booking races against a fresh read-only candidate copy and writes Allure evidence."
  (:require ["node:assert/strict" :as node-assert]
            ["node:crypto" :as crypto]
            ["node:path" :as path]
            [loyly.panel.candidate :as cand]
            [promesa.core :as p]))

(def ^:private out-dir "/out")
(def ^:private base-url "http://127.0.0.1:8901")
(def ^:private view-names ["postedList" "heaterSchedule" "invoicingSignals"])

(defn- json-request
  ([url-path] (json-request url-path "GET" nil))
  ([url-path method body]
   (p/let [init (if (some? body)
                  #js {:method method
                       :headers #js {"content-type" "application/json"}
                       :body (js/JSON.stringify (clj->js body))}
                  #js {:method method})
           res (js/fetch (str base-url url-path) init)
           parsed (p/then (.json res) js->clj)]
     (assoc parsed "status" (.-status res)))))

(defn- slot-payload [slot household]
  (let [res (get slot "resource")]
    (assoc slot "household" household "dressing-room" res "room" res)))

(defn- ok-status? [s]
  (and (>= s 200) (< s 300)))

(defn- assert-race-statuses! [index overlapped? row]
  (.equal node-assert overlapped? true (str "race " index " requests did not overlap"))
  (let [[ok-st ref-st] (vec (sort (get row "responses")))]
    (.equal node-assert (ok-status? ok-st) true (str "race " index " missing confirmation: " [ok-st ref-st]))
    (.equal node-assert (contains? #{400 409} ref-st) true (str "race " index " missing refusal: " [ok-st ref-st]))))

(defn- assert-winner-views! [views win-hh]
  (doseq [k view-names]
    (.equal node-assert (count (get views k)) 1 k))
  (.equal node-assert (str (get-in views ["postedList" 0 "household"])) (str win-hh))
  (let [inv0 (get-in views ["invoicingSignals" 0])
        payer (or (get inv0 "payer") (get inv0 "household") (get inv0 "apartment"))]
    (.equal node-assert (str payer) (str win-hh))))

(defn- release-and-verify-empty! [{:keys [index api slot winner win-hh]}]
  (p/let [released (cand/release-booking base-url (:bookings-path api)
                                         (get winner "id") win-hh
                                         (slot-payload slot win-hh))
          _ (.equal node-assert (ok-status? (get released "status")) true
                    (str "race " index " release failed: " (get released "status")))
          after-views (cand/read-derived-views base-url)]
    (doseq [k view-names]
      (.equal node-assert (count (get after-views k)) 0 (str "after release " k)))))

(defn- one-race [index api slot cases-atom]
  (let [first-answered? (atom false)
        p1 (p/then (json-request (:bookings-path api) "POST" (slot-payload slot "12"))
                   (fn [res] (reset! first-answered? true) res))
        p2 (json-request (:bookings-path api) "POST" (slot-payload slot "3"))
        overlapped? (not @first-answered?)]
    (p/let [[a b] (p/all [p1 p2])
            views (cand/read-derived-views base-url)
            schedule (json-request (:schedule-path api))
            selected (cand/find-slot-in-schedule schedule (get slot "resource") "Tuesday" "17:00")
            row {"index" index "overlapped" overlapped?
                 "responses" [(get a "status") (get b "status")]
                 "codes" [(or (get a "code") (get a "reason") (get a "rejection"))
                          (or (get b "code") (get b "reason") (get b "rejection"))]
                 "holder" (or (get selected "household") (get-in views ["postedList" 0 "household"]))
                 "viewCounts" (into {} (map (fn [k] [k (count (get views k))]) view-names))}]
      (swap! cases-atom conj row)
      (assert-race-statuses! index overlapped? row)
      (let [win-resp (first (filter #(ok-status? (get % "status")) [a b]))
            winner (or (get win-resp "booking") win-resp)
            win-hh (or (get winner "household") (get-in views ["postedList" 0 "household"]))]
        (assert-winner-views! views win-hh)
        (release-and-verify-empty! {:index index :api api :slot slot :winner winner :win-hh win-hh})))))

(defn- run-protocol-probe! [{:keys [step candidate-sha record server-atom stderr-atom api-atom slot-atom cases]}]
  (when-not (= (cand/tree-digest "/candidate" "impl") candidate-sha)
    (throw (js/Error. "Mounted candidate differs from the bound source digest")))
  (let [srv (cand/launch-candidate {:candidate "/candidate" :out out-dir :port 8901
                                    :env {"LOYLY_DATA" record "LOYLY_DATA_FILE" record}})]
    (reset! server-atom srv)
    (.on (.-stderr srv) "data" #(swap! stderr-atom str %)))
  (p/let [_ (step "Start fresh candidate in isolated room"
                  #(p/let [_ (cand/wait-for-http @server-atom base-url stderr-atom)
                           discovered (cand/discover-candidate-api base-url)
                           resource (cand/discover-booking-resource base-url "8")]
                     (reset! api-atom discovered)
                     (swap! slot-atom assoc "resource" resource)))
          _ (step "Run 100 overlapping two-household races with a fresh slot each time"
                  #(p/loop [i 0]
                     (when (< i 100)
                       (p/let [_ (one-race i @api-atom @slot-atom cases)]
                         (p/recur (inc i))))))]
    (step "Check the derived views after release"
          #(p/let [views (cand/read-derived-views base-url)]
             (doseq [k view-names]
               (.equal node-assert (count (get views k)) 0))))))

(defn- write-protocol-report! [{:keys [config uuid started candidate-sha cases steps failure]}]
  (let [attachment (str (.randomUUID crypto) "-attachment.json")]
    (p/let [_ (cand/write-json-file! (.join path out-dir attachment)
                                     {"candidate_sha256" candidate-sha "runs" @cases
                                      "total" (count @cases) "failure" failure})
            result (cand/write-allure-result!
                    out-dir
                    {:uuid uuid :name "One hundred overlapping races leave one holder"
                     :full-name "loyly.booking-core.01-010.protocol-panel"
                     :lifecycle "pre-production" :technique "acceptance" :tool "Node.js"
                     :status (if failure "failed" "passed") :start started :stop (js/Date.now)
                     :message (or failure "100/100 overlapping races confirmed one household, refused the other, and preserved all derived views.")
                     :labels [{"name" "feature" "value" (or (get config "feature") "Booking core")}
                              {"name" "story" "value" "Two households request the same free slot at once"}
                              {"name" "tag" "value" "@item-01-010"}]
                     :parameters [{"name" "candidate_sha256" "value" candidate-sha}
                                  {"name" "runs" "value" (str (count @cases))}]
                     :steps @steps
                     :attachments [{"name" "Protocol race observations" "source" attachment "type" "application/json"}]})]
      (println (js/JSON.stringify (clj->js {"status" (get result "status") "runs" (count @cases)})))
      (when failure (set! (.-exitCode js/process) 1)))))

(defn -main [& _]
  (let [uuid (.randomUUID crypto)
        started (js/Date.now)
        cases (atom [])
        {:keys [steps step]} (cand/make-stepper)
        server-atom (atom nil)
        stderr-atom (atom "")
        api-atom (atom {:bookings-path "/api/standing-slots" :schedule-path "/api/schedule"})
        slot-atom (atom {"resource" "pukuhuone 8" "weekday" "tuesday" "start" "17:00"})
        failure-atom (atom nil)]
    (p/let [config (cand/read-json-file (.join path out-dir "config.json"))
            candidate-sha (get config "candidate_sha256")
            _ (p/finally
               (p/catch
                (run-protocol-probe! {:step step :candidate-sha candidate-sha
                                      :record (.join path out-dir "record.json")
                                      :server-atom server-atom :stderr-atom stderr-atom
                                      :api-atom api-atom :slot-atom slot-atom :cases cases})
                (fn [err] (reset! failure-atom (or (.-stack err) (str err)))))
               #(cand/stop-server! @server-atom))]
      (write-protocol-report! {:config config :uuid uuid :started started :candidate-sha candidate-sha
                               :cases cases :steps steps :failure @failure-atom}))))
