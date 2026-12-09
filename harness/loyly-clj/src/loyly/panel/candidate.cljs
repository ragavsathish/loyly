(ns loyly.panel.candidate
  "Shared candidate process lifecycle, digesting, HTTP API/view discovery, and
  Allure step helpers for specialist panel workers running under nbb."
  (:require ["node:child_process" :as cp]
            ["node:fs" :as fs]
            ["node:fs/promises" :as fsp]
            ["node:path" :as path]
            ["node:timers/promises" :as timers]
            [clojure.string :as str]
            [loyly.allure :as allure]
            [loyly.platform :as plat]
            [promesa.core :as p]))

(defn- check! [ok? msg]
  (when-not ok? (throw (js/Error. msg))))

(defn tree-digest
  "Deterministic SHA-256 over sorted relative path, POSIX mode, and file bytes."
  [root prefix]
  (plat/tree-digest root prefix))

(defn read-json-file
  "Read and parse a UTF-8 JSON file into a Clojure map/vector."
  [file-path]
  (p/let [raw (.readFile fsp file-path "utf8")]
    (js->clj (js/JSON.parse raw))))

(defn write-json-file!
  "Write a Clojure data structure as pretty UTF-8 JSON."
  [file-path data]
  (.writeFile fsp file-path (js/JSON.stringify (clj->js data) nil 2)))

(defn write-allure-result!
  "Build and validate a canonical Allure lifecycle result via loyly.allure and write {uuid}-result.json."
  [out-dir spec]
  (let [result (allure/build-result spec)]
    (p/then (write-json-file! (.join path out-dir (str (get result "uuid") "-result.json")) result)
            (fn [_] result))))

(defn- build-launch-env [env node-options]
  (let [base-env (js/Object.assign #js {} (.-env js/process) (clj->js (or env {})))]
    (when node-options
      (let [existing (aget (.-env js/process) "NODE_OPTIONS")
            joined (str/join " " (remove str/blank? [existing node-options]))]
        (aset base-env "NODE_OPTIONS" joined)))
    base-env))

(defn launch-candidate
  "Copy read-only candidate into private out/runtime and spawn start.sh PORT."
  [{:keys [candidate out port env node-options]}]
  (let [runtime (.join path out "runtime")
        start-sh (.join path runtime "start.sh")]
    (check! (not (.existsSync fs runtime)) "specialist runtime already exists")
    (.mkdirSync fs runtime #js {:recursive true})
    (.cpSync fs candidate runtime #js {:recursive true :force false})
    (check! (.existsSync fs start-sh) "candidate has no start.sh")
    (.spawn cp start-sh #js [(str port)]
            #js {:cwd runtime :env (build-launch-env env node-options) :stdio #js ["ignore" "pipe" "pipe"]})))

(defn wait-for-http
  "Poll base/ up to 100 times (100ms apart) until HTTP 2xx or process exit."
  [server base output-atom]
  (p/loop [i 0]
    (cond
      (some? (.-exitCode server)) (throw (js/Error. (str "candidate exited: " @output-atom)))
      (>= i 100) (throw (js/Error. (str "candidate did not start: " @output-atom)))
      :else
      (p/let [ok? (p/catch (p/then (js/fetch (str base "/")) #(boolean (.-ok %))) (fn [_] false))]
        (if ok? true (p/do (.setTimeout timers 100) (p/recur (inc i))))))))

(defn stop-server!
  "Gracefully stop a spawned candidate child process with SIGTERM then SIGKILL."
  ([server] (stop-server! server 2000))
  ([server grace-ms]
   (if (and server (nil? (.-exitCode server)))
     (p/do
       (.kill server "SIGTERM")
       (js/Promise.race
        #js [(js/Promise. (fn [done] (.once server "exit" done)))
             (.setTimeout timers grace-ms)])
       (when (nil? (.-exitCode server))
         (.kill server "SIGKILL")))
     (p/resolved nil))))

(defn make-stepper
  "Create a stateful Allure step recorder returning {:steps atom :step fn}."
  []
  (let [steps (atom [])]
    {:steps steps
     :step (fn [label action]
             (let [idx (count @steps)
                   row {"name" label "status" "passed" "stage" "finished"
                        "start" (js/Date.now)}]
               (swap! steps conj row)
               (-> (p/then (p/resolved nil) (fn [_] (action)))
                   (p/catch (fn [err]
                              (swap! steps assoc-in [idx "status"] "failed")
                              (swap! steps assoc-in [idx "statusDetails"]
                                     {"message" (or (.-message err) (str err))})
                              (throw err)))
                   (p/finally (fn []
                                (swap! steps assoc-in [idx "stop"] (js/Date.now)))))))}))

(defn- normalize-derived-views [body]
  (let [posted (get body "postedList")
        heater (get body "heaterSchedule")
        invoicing (or (get body "invoicingSignals") (get body "billingSignals"))]
    (when (and (vector? posted) (vector? heater) (vector? invoicing))
      {"postedList" posted "heaterSchedule" heater "invoicingSignals" invoicing})))

(defn- try-combined-views [base fetcher]
  (p/loop [paths ["/api/views" "/api/state"]]
    (if-let [p0 (first paths)]
      (p/let [res (fetcher (str base p0))]
        (cond
          (.-ok res) (p/let [norm (p/then (.json res) #(normalize-derived-views (js->clj %)))]
                       (or norm (p/recur (rest paths))))
          (= 404 (.-status res)) (p/recur (rest paths))
          :else (throw (js/Error. (str p0 " HTTP " (.-status res))))))
      nil)))

(defn- fetch-split-view [base fetcher [k route]]
  (p/let [r0 (fetcher (str base route))
          res (if (and (= k "invoicingSignals") (= 404 (.-status r0)))
                (fetcher (str base "/api/billing-signals"))
                r0)
          _ (check! (.-ok res) (str route " HTTP " (.-status res)))
          body (p/then (.json res) js->clj)
          entries (or (get body "entries")
                      (get body k)
                      (when (= k "invoicingSignals") (get body "billingSignals")))]
    (check! (vector? entries) (str route " has no entries"))
    [k entries]))

(defn read-derived-views
  "Discover and read postedList, heaterSchedule, and invoicingSignals over public HTTP."
  ([base] (read-derived-views base js/fetch))
  ([base fetcher]
   (p/let [combined (try-combined-views base fetcher)]
     (if combined
       combined
       (let [routes [["postedList" "/api/posted-list"]
                     ["heaterSchedule" "/api/heater-schedule"]
                     ["invoicingSignals" "/api/invoicing-signals"]]]
         (p/then (p/all (map #(fetch-split-view base fetcher %) routes))
                 #(into {} %)))))))

(defn- slot-resource [s]
  (or (get s "resource") (get s "dressing-room") (get s "dressingRoom") (get s "room")))

(defn- room-resource [r]
  (or (get r "resource") (get r "dressing-room") (get r "dressingRoom") (get r "id") (get r "name")))

(defn- room->slots [r]
  (let [res (room-resource r)]
    (map #(assoc % "resource" (or (slot-resource %) res)) (get r "slots"))))

(defn- extract-slots [schedule]
  (let [direct (or (get schedule "slots") (get schedule "schedule"))]
    (if (vector? direct)
      direct
      (vec (mapcat room->slots (get schedule "rooms"))))))

(defn- probe-bookings-path [base fetcher affordance-ui?]
  (if affordance-ui?
    (p/resolved "/api/standing-slots")
    (p/loop [paths ["/api/standing-slots" "/api/bookings" "/bookings"]]
      (if-let [p0 (first paths)]
        (p/let [ok? (p/catch
                     (p/then (fetcher (str base p0))
                             #(and (not= 404 (.-status %)) (< (.-status %) 500)))
                     (fn [_] false))]
          (if ok? p0 (p/recur (rest paths))))
        "/api/bookings"))))

(defn- schedule-body? [body]
  (boolean (or (vector? (get body "slots"))
               (vector? (get body "rooms"))
               (vector? (get body "schedule")))))

(defn- probe-schedule-path [base fetcher]
  (p/loop [paths ["/api/schedule" "/api/state"]]
    (if-let [p0 (first paths)]
      (p/let [ok? (p/catch
                   (p/let [res (fetcher (str base p0))]
                     (if (.-ok res) (p/then (.json res) #(schedule-body? (js->clj %))) false))
                   (fn [_] false))]
        (if ok? p0 (p/recur (rest paths))))
      "/api/schedule")))

(defn discover-candidate-api
  "Discover bookings and schedule HTTP paths (affordances.yaml /api/standing-slots or legacy /api/bookings)."
  ([base] (discover-candidate-api base js/fetch))
  ([base fetcher]
   (p/let [html (p/catch (p/then (fetcher (str base "/")) #(.text %)) (fn [_] ""))
           affordance-ui? (str/includes? html "toolname=\"requestStandingSlot\"")
           bookings-path (probe-bookings-path base fetcher affordance-ui?)
           schedule-path (probe-schedule-path base fetcher)]
     {:bookings-path bookings-path :schedule-path schedule-path :affordance? affordance-ui?})))

(defn- release-attempts [bookings-path booking-id household slot-info]
  (let [give-up-body (if slot-info (assoc slot-info "household" household) {"household" household})]
    (vec (concat
          (when (= bookings-path "/api/standing-slots")
            [["/api/standing-slots/give-up" "POST" give-up-body]])
          (when booking-id
            [[(str bookings-path "/" booking-id) "DELETE" {"household" household}]
             [(str bookings-path "/" booking-id "/cancel") "POST" {"household" household}]
             [(str bookings-path "/" booking-id "/give-up") "POST" {"household" household}]])
          [["/api/standing-slots/give-up" "POST" give-up-body]]))))

(defn- parse-json-or-body [txt]
  (try
    (if (str/blank? txt) {} (js->clj (js/JSON.parse txt)))
    (catch :default _ {"body" txt})))

(defn release-booking
  "Release a standing booking across affordances.yaml POST /api/standing-slots/give-up or legacy /:id routes."
  ([base bookings-path booking-id household]
   (release-booking base bookings-path booking-id household nil js/fetch))
  ([base bookings-path booking-id household slot-info]
   (release-booking base bookings-path booking-id household slot-info js/fetch))
  ([base bookings-path booking-id household slot-info fetcher]
   (p/loop [rem-attempts (release-attempts bookings-path booking-id household slot-info)
            last-res {"status" 404}]
     (if-let [[p0 method payload] (first rem-attempts)]
       (p/let [res (fetcher (str base p0)
                            #js {:method method
                                 :headers #js {"content-type" "application/json"}
                                 :body (js/JSON.stringify (clj->js payload))})
               txt (.text res)
               out (assoc (parse-json-or-body txt) "status" (.-status res))]
         (if (contains? #{404 405} (.-status res))
           (p/recur (rest rem-attempts) out)
           out))
       last-res))))

(defn- find-room-in-slots [re slots]
  (some (fn [s]
          (let [rv (slot-resource s)]
            (when (or (.test re (str rv)) (.test re (str (get s "resourceName"))))
              rv)))
        slots))

(defn- discover-resource-from-api [base fetcher re]
  (p/loop [paths ["/api/schedule" "/api/state"]]
    (if-let [p0 (first paths)]
      (p/let [hit (p/catch
                   (p/let [res (fetcher (str base p0))]
                     (when (.-ok res)
                       (p/then (.json res) #(find-room-in-slots re (extract-slots (js->clj %))))))
                   (fn [_] nil))]
        (or hit (p/recur (rest paths))))
      nil)))

(defn- discover-resource-from-html [base fetcher re]
  (p/catch
   (p/let [res (fetcher (str base "/"))
           html (.text res)
           opt-re (js/RegExp. "<option[^>]*value=\"([^\"]*)\"[^>]*>([^<]*)</option>" "gi")]
     (some (fn [[_ val txt]] (when (or (.test re val) (.test re txt)) val))
           (re-seq opt-re html)))
   (fn [_] nil)))

(defn discover-booking-resource
  "Discover the exact resource identifier for a room number from schedule/state JSON or HTML."
  ([base] (discover-booking-resource base "8" js/fetch))
  ([base room-number] (discover-booking-resource base room-number js/fetch))
  ([base room-number fetcher]
   (let [re (js/RegExp. (str "\\b" room-number "\\b"))]
     (p/let [from-api (discover-resource-from-api base fetcher re)]
       (if from-api
         from-api
         (p/let [from-html (discover-resource-from-html base fetcher re)]
           (or from-html (str "pukuhuone " room-number))))))))

(defn- slot-time [s]
  (or (get s "start") (get s "startTime")))

(defn find-slot-in-schedule
  "Locate a slot entry matching resource/dressing-room, weekday (case-insensitive), and start/startTime."
  [schedule resource weekday start-time]
  (let [wl (str/lower-case (str weekday))
        res-s (str resource)]
    (some (fn [s]
            (when (and (= (str (slot-resource s)) res-s)
                       (= (str/lower-case (str (get s "weekday"))) wl)
                       (= (slot-time s) start-time))
              s))
          (extract-slots schedule))))
