(ns loyly.panel.protocol
  "Specialist protocol race panel worker: runs 100 overlapping two-household
  booking races against a fresh read-only candidate copy and writes Allure evidence."
  (:require ["node:assert/strict" :as node-assert]
            ["node:crypto" :as crypto]
            ["node:path" :as path]
            [clojure.string :as str]
            [loyly.panel.candidate :as cand]
            [promesa.core :as p]))

(def ^:private out-dir "/out")
(def ^:private base-url "http://127.0.0.1:8901")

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

(defn- one-race [index api slot cases-atom]
  (let [first-answered? (atom false)
        p1 (p/then (json-request (:bookings-path api) "POST" (assoc slot "household" "12"))
                   (fn [res] (reset! first-answered? true) res))
        p2 (json-request (:bookings-path api) "POST" (assoc slot "household" "3"))
        overlapped? (not @first-answered?)]
    (p/let [[a b] (p/all [p1 p2])
            booking (json-request (:bookings-path api))
            views (cand/read-derived-views base-url)
            schedule (json-request (:schedule-path api))
            selected (cand/find-slot-in-schedule schedule (get slot "resource") "Tuesday" "17:00")
            view-names ["postedList" "heaterSchedule" "invoicingSignals"]
            row {"index" index
                 "overlapped" overlapped?
                 "responses" [(get a "status") (get b "status")]
                 "codes" [(or (get a "code") (get a "reason"))
                          (or (get b "code") (get b "reason"))]
                 "holder" (get selected "household")
                 "bookingCount" (count (get booking "bookings"))
                 "viewCounts" (into {} (map (fn [k] [k (count (get views k))]) view-names))}]
      (swap! cases-atom conj row)
      (.equal node-assert overlapped? true (str "race " index " requests did not overlap"))
      (.deepEqual node-assert (clj->js (sort (get row "responses"))) #js [201 409] (str "race " index " responses"))
      (let [winner (get (first (filter #(= 201 (get % "status")) [a b])) "booking")
            loser (first (filter #(= 409 (get % "status")) [a b]))]
        (.equal node-assert (str/lower-case (str (or (get loser "code") (get loser "reason") ""))) "held")
        (.equal node-assert (count (get booking "bookings")) 1)
        (.equal node-assert (get-in booking ["bookings" 0 "id"]) (get winner "id"))
        (.equal node-assert (str/lower-case (str (or (get selected "state") (get selected "status") ""))) "held")
        (.equal node-assert (get selected "household") (get winner "household"))
        (doseq [k view-names]
          (.equal node-assert (count (get views k)) 1 k))
        (.equal node-assert (get-in views ["postedList" 0 "household"]) (get winner "household"))
        (.equal node-assert (get-in views ["invoicingSignals" 0 "payer"]) (get winner "household"))
        (p/let [released (cand/release-booking base-url (:bookings-path api)
                                               (get winner "id") (get winner "household"))
                _ (.equal node-assert (get released "status") 200)
                after (json-request (:schedule-path api))
                after-slot (cand/find-slot-in-schedule after (get slot "resource") "Tuesday" "17:00")]
          (.equal node-assert (str/lower-case (str (or (get after-slot "state") (get after-slot "status") ""))) "free"))))))

(defn -main [& _]
  (let [uuid (.randomUUID crypto)
        started (js/Date.now)
        cases (atom [])
        {:keys [steps step]} (cand/make-stepper)
        record (.join path out-dir "record.json")
        server-atom (atom nil)
        stderr-atom (atom "")
        api-atom (atom {:bookings-path "/api/bookings" :schedule-path "/api/schedule"})
        slot-atom (atom {"resource" "pukuhuone 8" "weekday" "Tuesday" "start" "17:00"})]
    (p/let [config (cand/read-json-file (.join path out-dir "config.json"))
            candidate-sha (get config "candidate_sha256")
            failure-atom (atom nil)
            _ (p/finally
               (p/catch
                (p/do
                  (when-not (= (cand/tree-digest "/candidate" "impl") candidate-sha)
                    (throw (js/Error. "Mounted candidate differs from the bound source digest")))
                  (let [srv (cand/launch-candidate
                             {:candidate "/candidate" :out out-dir :port 8901
                              :env {"LOYLY_DATA" record "LOYLY_DATA_FILE" record}})]
                    (reset! server-atom srv)
                    (.on (.-stderr srv) "data" (fn [chunk] (swap! stderr-atom str chunk))))
                  (step "Start fresh candidate in isolated room"
                        #(p/let [_ (cand/wait-for-http @server-atom base-url stderr-atom)
                                 discovered (cand/discover-candidate-api base-url)
                                 resource (cand/discover-booking-resource base-url "8")]
                           (reset! api-atom discovered)
                           (swap! slot-atom assoc "resource" resource)))
                  (step "Run 100 overlapping two-household races with a fresh slot each time"
                        #(p/loop [i 0]
                           (when (< i 100)
                             (p/let [_ (one-race i @api-atom @slot-atom cases)]
                               (p/recur (inc i))))))
                  (step "Check the durable record and derived views after release"
                        #(p/let [stored (cand/read-json-file record)
                                 active (remove (fn [b] (get b "endedAt")) (or (get stored "bookings") []))
                                 _ (.equal node-assert (count active) 0)
                                 views (cand/read-derived-views base-url)]
                           (doseq [k ["postedList" "heaterSchedule" "invoicingSignals"]]
                             (.equal node-assert (count (get views k)) 0)))))
                (fn [err]
                  (reset! failure-atom (or (.-stack err) (str err)))))
               (fn [] (cand/stop-server! @server-atom)))
            failure @failure-atom
            attachment (str (.randomUUID crypto) "-attachment.json")
            _ (cand/write-json-file! (.join path out-dir attachment)
                                     {"candidate_sha256" candidate-sha
                                      "runs" @cases
                                      "total" (count @cases)
                                      "failure" failure})
            result {"uuid" uuid
                    "name" "One hundred overlapping races leave one holder"
                    "fullName" "loyly.booking-core.01-010.protocol-panel"
                    "historyId" "loyly.booking-core.01-010.protocol-panel"
                    "testCaseId" "loyly.booking-core.01-010.protocol-panel"
                    "status" (if failure "failed" "passed")
                    "stage" "finished"
                    "start" started
                    "stop" (js/Date.now)
                    "statusDetails" {"message" (or failure
                                                   "100/100 overlapping races confirmed one household, refused the other, and preserved all derived views.")}
                    "labels" [{"name" "lifecycle" "value" "pre-production"}
                              {"name" "technique" "value" "acceptance"}
                              {"name" "tool" "value" "Node.js"}
                              {"name" "feature" "value" "Booking core"}
                              {"name" "story" "value" "Two households request the same free slot at once"}
                              {"name" "tag" "value" "@item-01-010"}]
                    "parameters" [{"name" "candidate_sha256" "value" candidate-sha}
                                  {"name" "runs" "value" (str (count @cases))}]
                    "steps" @steps
                    "attachments" [{"name" "Protocol race observations"
                                    "source" attachment
                                    "type" "application/json"}]}]
      (cand/write-json-file! (.join path out-dir (str uuid "-result.json")) result)
      (println (js/JSON.stringify (clj->js {"status" (get result "status") "runs" (count @cases)})))
      (when failure (set! (.-exitCode js/process) 1)))))
