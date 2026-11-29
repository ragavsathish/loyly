(ns loyly.panel.candidate
  "Shared candidate process lifecycle, digesting, HTTP API/view discovery, and
  Allure step helpers for specialist panel workers running under nbb."
  (:require ["node:child_process" :as cp]
            ["node:crypto" :as crypto]
            ["node:fs" :as fs]
            ["node:fs/promises" :as fsp]
            ["node:path" :as path]
            ["node:timers/promises" :as timers]
            [clojure.string :as str]
            [promesa.core :as p]))

(defn tree-digest
  "Deterministic SHA-256 over sorted relative path, POSIX mode, and file bytes."
  [root prefix]
  (let [hash (.createHash crypto "sha256")]
    (letfn [(walk [dir current]
              (doseq [entry (sort (js->clj (.readdirSync fs dir)))]
                (let [target (.join path dir entry)
                      relative (str current "/" entry)
                      st (.lstatSync fs target)]
                  (cond
                    (.isDirectory st) (walk target relative)
                    (.isFile st) (do (.update hash relative)
                                     (.update hash "\u0000")
                                     (.update hash (str (bit-and (.-mode st) 0777)))
                                     (.update hash "\u0000")
                                     (.update hash (.readFileSync fs target))
                                     (.update hash "\u0000"))
                    :else (throw (js/Error. (str "candidate has a symlink or special file: " relative)))))))]
      (walk root prefix))
    (.digest hash "hex")))

(defn read-json-file
  "Read and parse a UTF-8 JSON file into a Clojure map/vector."
  [file-path]
  (p/let [raw (.readFile fsp file-path "utf8")]
    (js->clj (js/JSON.parse raw))))

(defn write-json-file!
  "Write a Clojure data structure as pretty UTF-8 JSON."
  [file-path data]
  (.writeFile fsp file-path (js/JSON.stringify (clj->js data) nil 2)))

(defn launch-candidate
  "Copy read-only candidate into private out/runtime and spawn start.sh PORT."
  [{:keys [candidate out port env node-options]}]
  (let [runtime (.join path out "runtime")
        start-sh (.join path runtime "start.sh")]
    (when (.existsSync fs runtime)
      (throw (js/Error. "specialist runtime already exists")))
    (.mkdirSync fs runtime #js {:recursive true})
    (.cpSync fs candidate runtime #js {:recursive true :force false})
    (when-not (.existsSync fs start-sh)
      (throw (js/Error. "candidate has no start.sh")))
    (let [base-env (js/Object.assign #js {} (.-env js/process) (clj->js (or env {})))
          _ (when node-options
              (let [existing (aget (.-env js/process) "NODE_OPTIONS")
                    joined (str/join " " (remove str/blank? [existing node-options]))]
                (aset base-env "NODE_OPTIONS" joined)))]
      (.spawn cp start-sh #js [(str port)]
              #js {:cwd runtime :env base-env :stdio #js ["ignore" "pipe" "pipe"]}))))

(defn wait-for-http
  "Poll base/ up to 100 times (100ms apart) until HTTP 2xx or process exit."
  [server base output-atom]
  (p/loop [i 0]
    (cond
      (some? (.-exitCode server))
      (throw (js/Error. (str "candidate exited: " @output-atom)))

      (>= i 100)
      (throw (js/Error. (str "candidate did not start: " @output-atom)))

      :else
      (p/let [ok? (p/catch
                   (p/let [res (js/fetch (str base "/"))]
                     (boolean (.-ok res)))
                   (fn [_] false))]
        (if ok?
          true
          (p/do (.setTimeout timers 100)
                (p/recur (inc i))))))))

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
      {"postedList" posted
       "heaterSchedule" heater
       "invoicingSignals" invoicing})))

(defn read-derived-views
  "Discover and read postedList, heaterSchedule, and invoicingSignals over public HTTP."
  ([base] (read-derived-views base js/fetch))
  ([base fetcher]
   (p/let [combined (p/loop [paths ["/api/views" "/api/state"]]
                      (if-let [p0 (first paths)]
                        (p/let [res (fetcher (str base p0))]
                          (cond
                            (.-ok res)
                            (p/let [js-body (.json res)
                                    norm (normalize-derived-views (js->clj js-body))]
                              (if norm norm (p/recur (rest paths))))

                            (= 404 (.-status res))
                            (p/recur (rest paths))

                            :else
                            (throw (js/Error. (str p0 " HTTP " (.-status res))))))
                        nil))]
     (if combined
       combined
       (let [routes [["postedList" "/api/posted-list"]
                     ["heaterSchedule" "/api/heater-schedule"]
                     ["invoicingSignals" "/api/invoicing-signals"]]]
         (p/let [pairs (p/all
                        (map (fn [[k route]]
                               (p/let [r0 (fetcher (str base route))
                                       res (if (and (= k "invoicingSignals") (= 404 (.-status r0)))
                                             (fetcher (str base "/api/billing-signals"))
                                             r0)]
                                 (when-not (.-ok res)
                                   (throw (js/Error. (str route " HTTP " (.-status res)))))
                                 (p/let [body (p/then (.json res) js->clj)
                                         entries (or (get body "entries")
                                                     (get body k)
                                                     (when (= k "invoicingSignals")
                                                       (get body "billingSignals")))]
                                   (when-not (vector? entries)
                                     (throw (js/Error. (str route " has no entries"))))
                                   [k entries])))
                             routes))]
           (into {} pairs)))))))

(defn- extract-slots [schedule]
  (cond
    (vector? (get schedule "slots")) (get schedule "slots")
    (vector? (get schedule "schedule")) (get schedule "schedule")
    :else (vec (for [r (or (get schedule "rooms") [])
                     s (or (get r "slots") [])]
                 (assoc s "resource"
                        (or (get s "resource") (get r "resource") (get r "id") (get r "name")))))))

(defn discover-candidate-api
  "Discover bookings and schedule HTTP paths (/api/bookings vs /bookings, /api/schedule vs /api/state)."
  ([base] (discover-candidate-api base js/fetch))
  ([base fetcher]
   (p/let [bookings-path
           (p/loop [paths ["/api/bookings" "/bookings"]]
             (if-let [p0 (first paths)]
               (p/let [ok? (p/catch (p/then (fetcher (str base p0)) #(boolean (.-ok %))) (fn [_] false))]
                 (if ok? p0 (p/recur (rest paths))))
               "/api/bookings"))
           schedule-path
           (p/loop [paths ["/api/schedule" "/api/state"]]
             (if-let [p0 (first paths)]
               (p/let [ok? (p/catch
                            (p/let [res (fetcher (str base p0))]
                              (if (.-ok res)
                                (p/let [body (p/then (.json res) js->clj)]
                                  (boolean (or (vector? (get body "slots"))
                                               (vector? (get body "rooms"))
                                               (vector? (get body "schedule")))))
                                false))
                            (fn [_] false))]
                 (if ok? p0 (p/recur (rest paths))))
               "/api/schedule"))]
     {:bookings-path bookings-path :schedule-path schedule-path})))

(defn release-booking
  "Release a standing booking across DELETE /:id, POST /:id/cancel, or POST /:id/give-up."
  ([base bookings-path booking-id household]
   (release-booking base bookings-path booking-id household js/fetch))
  ([base bookings-path booking-id household fetcher]
   (let [attempts [[(str bookings-path "/" booking-id) "DELETE"]
                   [(str bookings-path "/" booking-id "/cancel") "POST"]
                   [(str bookings-path "/" booking-id "/give-up") "POST"]]]
     (p/loop [rem-attempts attempts last-res {"status" 404}]
       (if-let [[p0 method] (first rem-attempts)]
         (p/let [res (fetcher (str base p0)
                              #js {:method method
                                   :headers #js {"content-type" "application/json"}
                                   :body (js/JSON.stringify #js {:household household})})
                 txt (.text res)
                 parsed (try
                          (if (str/blank? txt) {} (js->clj (js/JSON.parse txt)))
                          (catch :default _ {"body" txt}))
                 out (assoc parsed "status" (.-status res))]
           (if (and (not= 404 (.-status res)) (not= 405 (.-status res)))
             out
             (p/recur (rest rem-attempts) out)))
         last-res)))))

(defn discover-booking-resource
  "Discover the exact resource identifier for a room number from schedule/state JSON or HTML options."
  ([base] (discover-booking-resource base "8" js/fetch))
  ([base room-number] (discover-booking-resource base room-number js/fetch))
  ([base room-number fetcher]
   (let [re (js/RegExp. (str "\\b" room-number "\\b"))]
     (p/let [from-api
             (p/loop [paths ["/api/schedule" "/api/state"]]
               (if-let [p0 (first paths)]
                 (p/let [hit (p/catch
                              (p/let [res (fetcher (str base p0))]
                                (when (.-ok res)
                                  (p/let [body (p/then (.json res) js->clj)
                                          slots (extract-slots body)]
                                    (some (fn [s]
                                            (when (or (.test re (str (get s "resource")))
                                                      (.test re (str (get s "resourceName"))))
                                              (get s "resource")))
                                          slots))))
                              (fn [_] nil))]
                   (if hit hit (p/recur (rest paths))))
                 nil))]
       (if from-api
         from-api
         (p/let [from-html
                 (p/catch
                  (p/let [res (fetcher (str base "/"))
                          html (.text res)]
                    (some (fn [[_ val txt]]
                            (when (or (.test re val) (.test re txt)) val))
                          (re-seq #"(?i)<option[^>]*value=\"([^\"]*)\"[^>]*>([^<]*)</option>" html)))
                  (fn [_] nil))]
           (or from-html (str "pukuhuone " room-number))))))))

(defn find-slot-in-schedule
  "Locate a slot entry matching resource, weekday, and start/startTime."
  [schedule resource weekday start-time]
  (some (fn [s]
          (when (and (= (get s "resource") resource)
                     (= (get s "weekday") weekday)
                     (or (= (get s "start") start-time)
                         (= (get s "startTime") start-time)))
            s))
        (extract-slots schedule)))
