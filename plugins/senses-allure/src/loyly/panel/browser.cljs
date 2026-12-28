(ns loyly.panel.browser
  "Specialist Playwright browser journey panel worker: verifies booking a free
  standing slot through the rendered UI and checking all three derived views."
  (:require ["node:crypto" :as crypto]
            ["node:fs" :as fs]
            ["node:fs/promises" :as fsp]
            ["node:path" :as path]
            ["playwright-core" :as pw]
            [clojure.string :as str]
            [loyly.panel.candidate :as cand]
            [promesa.core :as p]))

(def ^:private root-dir "/out")
(def ^:private candidate-dir "/candidate")

(defn- assert! [ok? msg]
  (when-not ok? (throw (js/Error. msg))))

(defn- add-attachment! [{:keys [artifacts allure attachments-atom file-name label mime]}]
  (let [ext (last (str/split file-name #"\."))
        src (str (.randomUUID crypto) "-attachment." ext)]
    (p/let [_ (.copyFile fsp (.join path artifacts file-name) (.join path allure src))]
      (swap! attachments-atom conj {"name" label "source" src "type" mime}))))

(defn- inspect-linked-schedule [page base]
  (p/loop [routes [["posted-list" true] ["heater-schedule" false] ["billing-signals" true]]]
    (when-let [[route needs-hh?] (first routes)]
      (p/let [_ (.goto page (str base "/" route))
              txt (.innerText (.locator page "main"))]
        (assert! (and (str/includes? txt "17:00")
                      (or (not needs-hh?) (str/includes? txt "Apartment 12")))
                 (str route " does not show the holding"))
        (p/recur (rest routes))))))

(defn- inspect-current-ui [page]
  (p/let [_ (.click (.locator page "[data-page=\"views\"]"))
          cards (.locator page "#derived-views .view-card")
          _ (.waitFor (.first cards))
          cnt (.count cards)
          _ (assert! (= 3 cnt) "Three derived view cards missing")
          all-cards (.all cards)]
    (p/loop [rem-cards (vec all-cards)]
      (when-let [c (first rem-cards)]
        (p/let [txt (.innerText c)]
          (assert! (or (str/includes? txt "Apartment 12") (str/includes? txt "Scheduled"))
                   "Derived view does not show the holding")
          (assert! (str/includes? txt "17:00") "Derived view omits the time")
          (p/recur (rest rem-cards)))))))

(defn- inspect-server-rendered [page base ui-variant]
  (if ui-variant
    (p/loop [vnames ["posted-list" "heater-schedule" "invoicing-signals"]]
      (when-let [vname (first vnames)]
        (p/let [_ (.goto page (str base "/?view=" vname "&household=12"))
                txt (.innerText (.locator page "main"))]
          (assert! (and (str/includes? txt "17:00")
                        (or (= vname "heater-schedule") (str/includes? txt "Apartment 12")))
                   (str vname " is not visible"))
          (p/recur (rest vnames)))))
    (p/let [_ (.goto page (str base "/views"))
            txt (.innerText (.locator page "main"))]
      (assert! (every? #(str/includes? txt %)
                       ["Apartment 12" "17:00" "Posted slot list" "Heater schedule" "Invoicing signals"])
               "Derived views are not visible together"))))

(defn- inspect-modern-ui [page]
  (p/let [_ (.click (.locator page "[data-tab=\"views\"]"))
          view (.locator page "#panel-views")
          txt (.innerText view)
          _ (assert! (str/includes? txt "Apartment 12") "Posted view does not name apartment 12")]
    (p/loop [vnames ["heaterSchedule" "invoicingSignals"]]
      (when-let [vname (first vnames)]
        (p/let [_ (.click (.locator page (str "[data-view=\"" vname "\"]")))
                vtxt (.innerText view)]
          (assert! (str/includes? vtxt (if (= vname "invoicingSignals") "Apartment 12" "17:00"))
                   (str vname " not visible"))
          (p/recur (rest vnames)))))))

(defn- inspect-legacy-ops [page]
  (let [ops (.locator page "#operations")]
    (p/let [_ (.click (.locator (.nth (.locator ops "details") 1) "summary"))
            _ (.click (.locator (.nth (.locator ops "details") 2) "summary"))
            txt (.innerText ops)]
      (assert! (str/includes? txt "Apartment 12") "Posted or billing view does not name apartment 12")
      (assert! (str/includes? txt "17:00–18:30") "Heater window missing from expanded UI"))))

(defn- inspect-ui-views [page base {:keys [linked-schedule current-ui server-rendered ui-variant modern]}]
  (cond
    linked-schedule (inspect-linked-schedule page base)
    current-ui (inspect-current-ui page)
    server-rendered (inspect-server-rendered page base ui-variant)
    modern (inspect-modern-ui page)
    :else (inspect-legacy-ops page)))

(defn- booking-response? [r]
  (and (str/ends-with? (.url r) "/api/bookings")
       (= "POST" (.method (.request r)))))

(defn- detect-static-ui-flags []
  (let [ui-variant (.existsSync fs (.join path candidate-dir "ui.mjs"))
        server-rendered (or ui-variant (.existsSync fs (.join path candidate-dir "web.mjs")))]
    (p/let [modern (if (and (not server-rendered) (.existsSync fs (.join path candidate-dir "contract.json")))
                     (p/then (cand/read-json-file (.join path candidate-dir "contract.json"))
                             #(= "/api/bookings" (get-in % ["request" "path"])))
                     false)]
      {:ui-variant ui-variant :server-rendered server-rendered :modern modern})))

(defn- free-slot-locator [pg {:keys [current-ui linked-schedule server-rendered ui-variant modern]}]
  (cond
    current-ui (.locator pg "button.slot[data-day=\"Tuesday\"][data-start=\"17:00\"]")
    linked-schedule (.getByRole pg "link" #js {:name "Book pukuhuone 8 Tuesday 17:00"})
    server-rendered (.getByRole pg "link" #js {:name (if ui-variant
                                                       #"Choose pukuhuone 8, Tuesday at 17:00"
                                                       #"Request pukuhuone 8, Tuesday, 17:00")})
    modern (.locator pg "button.slot[data-slot=\"ph8|Tuesday|17:00\"]")
    :else (.getByRole pg "link" #js {:name "Request Tuesday 17:00 in Pukuhuone 8"})))

(defn- open-and-inspect-slot [{:keys [pg base artifacts static-flags ui-flags observations]}]
  (p/let [_ (.goto pg base #js {:waitUntil "networkidle"})
          title (.title pg)
          _ (assert! (str/includes? title "Löyly") "Unexpected page title")
          aff-ui (>= (.count (.locator pg "form[toolname=\"requestStandingSlot\"]")) 1)
          cur-ui (and (not aff-ui) (= 1 (.count (.locator pg "#request-dialog"))))
          linked (and (not aff-ui) (= 1 (.count (.getByRole pg "link" #js {:name "Book pukuhuone 8 Tuesday 17:00"}))))
          flags (merge static-flags {:affordance-ui aff-ui :current-ui cur-ui :linked-schedule linked})
          _ (reset! ui-flags flags)]
    (p/do
      (when-not aff-ui
        (p/let [cnt (.count (free-slot-locator pg flags))]
          (assert! (= 1 cnt) "Expected one free room 8 Tuesday 17:00 slot")))
      (swap! observations assoc-in ["checks" "initialFreeSlot"] true)
      (.screenshot pg #js {:path (.join path artifacts "before.png") :fullPage true}))))

(defn- fill-select-or-input [el select-fn fallback-val]
  (p/let [tag (.evaluate el (js/Function. "el" "return el.tagName.toLowerCase()"))]
    (if (= tag "select") (select-fn el) (.fill el fallback-val))))

(defn- submit-affordance-form [{:keys [pg base observations]}]
  (let [form (.first (.locator pg "form[toolname=\"requestStandingSlot\"]"))]
    (p/let [_ (.fill (.getByLabel form "Apartment") "12")
            _ (fill-select-or-input (.getByLabel form "Dressing room")
                                    #(.selectOption % #js {:label #"8"})
                                    "pukuhuone 8")
            _ (fill-select-or-input (.getByLabel form "Day")
                                    #(p/catch (.selectOption % "tuesday") (fn [_] (.selectOption % "Tuesday")))
                                    "tuesday")
            _ (.fill (.getByLabel form "Start") "17:00")
            _ (.click (.getByRole form "button" #js {:name #"Request"}))
            _ (.waitForLoadState pg "networkidle")
            views (cand/read-derived-views base)
            _ (doseq [k ["postedList" "heaterSchedule" "invoicingSignals"]]
                (assert! (= 1 (count (get views k))) (str "Affordance booking missing derived view " k)))
            body-txt (.innerText (.locator pg "body"))]
      (assert! (and (str/includes? body-txt "12") (str/includes? body-txt "17:00"))
               "Affordance UI did not render confirmed booking")
      (swap! observations assoc-in ["checks" "formConfirmation"] true))))

(defn- field-locator [pg {:keys [current-ui linked-schedule server-rendered]} nm]
  (cond
    current-ui (.locator pg (str "#request-form [name=\"" nm "\"]"))
    linked-schedule (.locator pg (str "form[action=\"/bookings\"] [name=\"" nm "\"]"))
    server-rendered (.locator pg (str "[name=\"" nm "\"]"))
    :else (.locator pg (str "#" nm))))

(defn- confirm-legacy-submit [pg {:keys [linked-schedule current-ui server-rendered ui-variant modern]}]
  (cond
    linked-schedule
    (p/let [_ (.fill (field-locator pg {:linked-schedule true} "household") "12")
            [nav _] (p/all [(.waitForNavigation pg) (.click (.getByRole pg "button" #js {:name #"Confirm standing slot"}))])
            st (when nav (.status nav))
            sc (.count (.getByRole pg "status"))]
      (assert! (= 200 st) (str "Booking form status " st))
      (assert! (= 1 sc) "Confirmation notice missing"))

    current-ui
    (p/let [[resp _] (p/all [(.waitForResponse pg booking-response?) (.click (.locator pg "#submit-request"))])
            _ (assert! (= 201 (.status resp)) "Booking form did not confirm over HTTP")
            _ (.waitFor (.locator pg "#notice:not([hidden])"))
            txt (.innerText (.locator pg "#notice"))]
      (assert! (str/includes? txt "Confirmed") "Confirmation notice missing"))

    server-rendered
    (p/let [_ (when ui-variant (.fill (.first (.locator pg "[name=\"household\"]")) "12"))
            [nav _] (p/all [(.waitForNavigation pg) (.click (.getByRole pg "button" #js {:name #"Request standing slot"}))])
            st (when nav (.status nav))
            sc (.count (.getByRole pg "status"))]
      (assert! (or (= 200 st) (= 201 st)) (str "Booking form status " st))
      (assert! (= 1 sc) "Confirmation notice missing"))

    modern
    (p/let [[resp _] (p/all [(.waitForResponse pg booking-response?) (.click (.getByRole pg "button" #js {:name #"Confirm standing slot"}))])
            _ (assert! (= 201 (.status resp)) "Booking form did not confirm over HTTP")
            txt (.innerText (.locator pg "#request-result"))]
      (assert! (str/includes? txt "Confirmed") "Confirmation notice missing"))

    :else
    (p/let [[nav _] (p/all [(.waitForNavigation pg) (.click (.getByRole pg "button" #js {:name #"Request standing slot"}))])
            st (when nav (.status nav))
            sc (.count (.getByText (.getByRole pg "status") "All set"))]
      (assert! (= 200 st) (str "Booking form status " st))
      (assert! (= 1 sc) "Confirmation notice missing"))))

(defn- submit-legacy-form [{:keys [pg flags observations]}]
  (let [{:keys [server-rendered ui-variant]} flags]
    (p/let [_ (.click (free-slot-locator pg flags))
            rv (.inputValue (field-locator pg flags "resource"))
            wv (.inputValue (field-locator pg flags "weekday"))
            sv (.inputValue (field-locator pg flags "start"))
            _ (assert! (= rv (if (and server-rendered (not ui-variant)) "pukuhuone 8" "ph8")) "Room selection failed")
            _ (assert! (= wv "Tuesday") "Weekday selection failed")
            _ (assert! (= sv "17:00") "Start selection failed")
            _ (confirm-legacy-submit pg flags)]
      (swap! observations assoc-in ["checks" "formConfirmation"] true))))

(defn- page-fetcher [pg]
  (fn [url]
    (p/let [r (.get (.-request pg) url)]
      #js {:ok (.ok r) :status (.status r) :json (fn [] (.json r)) :text (fn [] (.text r))})))

(defn- view-actor-values [slot views flexible-keys?]
  (let [posted0 (get-in views ["postedList" 0])
        inv0 (get-in views ["invoicingSignals" 0])]
    (if flexible-keys?
      {:slot-hh (str (or (get slot "household") (get slot "apartment") ""))
       :posted-hh (str (or (get posted0 "household") (get posted0 "apartment") ""))
       :billing-payer (str (or (get inv0 "payer") (get inv0 "household") (get inv0 "apartment") ""))}
      {:slot-hh (str (get slot "household"))
       :posted-hh (str (get posted0 "household"))
       :billing-payer (str (get inv0 "payer"))})))

(defn- verify-api-schedule-and-views [pg base {:keys [flexible-keys?]}]
  (let [fetcher (page-fetcher pg)]
    (p/let [api (cand/discover-candidate-api base fetcher)
            sres (.get (.-request pg) (str base (:schedule-path api)))
            sched (p/then (.json sres) js->clj)
            res-id (cand/discover-booking-resource base "8" fetcher)
            slot (cand/find-slot-in-schedule sched res-id "Tuesday" "17:00")
            views (cand/read-derived-views base fetcher)
            {:keys [slot-hh posted-hh billing-payer]} (view-actor-values slot views flexible-keys?)
            status-l (str/lower-case (str (or (get slot "status") (get slot "state") "")))]
      (assert! (and (= "held" status-l) (= "12" slot-hh))
               (str "Schedule mismatch: " (js/JSON.stringify (clj->js slot))))
      (assert! (every? #(= 1 (count (get views %))) ["postedList" "heaterSchedule" "invoicingSignals"])
               (str "Derived view counts: " (js/JSON.stringify (clj->js views))))
      (assert! (= "12" posted-hh) "Posted list household mismatch")
      (assert! (= "12" billing-payer) "Billing payer mismatch")
      {:slot slot :views views})))

(defn- finish-views-step! [{:keys [pg artifacts observations page-errors slot views check-key]}]
  (swap! observations assoc-in ["checks" "scheduleSlot"] slot)
  (swap! observations assoc-in ["checks" "derivedViewCounts"] (into {} (map (fn [[k v]] [k (count v)]) views)))
  (swap! observations assoc-in ["checks" check-key] true)
  (swap! observations assoc-in ["checks" "pageErrors"] @page-errors)
  (assert! (empty? @page-errors) (str "Browser page errors: " (str/join "; " @page-errors)))
  (.screenshot pg #js {:path (.join path artifacts "after.png") :fullPage true}))

(defn- verify-affordance-views [{:keys [pg base artifacts observations page-errors]}]
  (p/let [_ (.reload pg #js {:waitUntil "networkidle"})
          body-txt (.innerText (.locator pg "body"))
          _ (assert! (and (str/includes? body-txt "12") (str/includes? body-txt "17:00"))
                     "Affordance UI lost booking after reload")
          {:keys [slot views]} (verify-api-schedule-and-views pg base {:flexible-keys? true})]
    (finish-views-step! {:pg pg :artifacts artifacts :observations observations
                         :page-errors page-errors :slot slot :views views
                         :check-key "affordanceUiVerified"})))

(defn- holdings-locator [pg {:keys [linked-schedule current-ui server-rendered ui-variant modern]}]
  (cond
    linked-schedule (.locator pg ".holdings .holding")
    current-ui (.locator pg "#all-holdings .holding-item")
    server-rendered (.locator pg (if ui-variant ".holdings table tbody tr" ".booking-card"))
    modern (.locator pg "#my-bookings .booking-card")
    :else (.locator pg "#holdings .holding-card")))

(defn- open-holdings-view [pg base {:keys [linked-schedule current-ui server-rendered ui-variant modern]}]
  (cond
    linked-schedule (.goto pg (str base "/holdings?household=12"))
    current-ui (.click (.locator pg "[data-page=\"holdings\"]"))
    server-rendered (.goto pg (if ui-variant (str base "/?household=12") (str base "/my-slots?household=12")))
    modern (.click (.locator pg "[data-tab=\"mine\"]"))))

(defn- verify-legacy-views [{:keys [pg base artifacts flags observations page-errors]}]
  (p/let [_ (open-holdings-view pg base flags)
          holdings (holdings-locator pg flags)
          hc (.count holdings)
          _ (assert! (= 1 hc) "Expected one standing holding card")
          ht (.innerText holdings)
          _ (assert! (and (str/includes? ht "Tuesday") (str/includes? ht "17:00")) "Holding details missing")
          {:keys [slot views]} (verify-api-schedule-and-views pg base {:flexible-keys? false})
          _ (inspect-ui-views pg base flags)]
    (finish-views-step! {:pg pg :artifacts artifacts :observations observations
                         :page-errors page-errors :slot slot :views views
                         :check-key "expandedDerivedViewsVisible"})))

(defn- launch-browser-page! [{:keys [browser-atom context-atom page-atom trace-started observations page-errors]}]
  (p/let [b (.launch (.-chromium pw)
                     #js {:headless true
                          :executablePath (or (aget (.-env js/process) "PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH")
                                              "/usr/bin/chromium-browser")
                          :args #js ["--no-sandbox" "--disable-dev-shm-usage"]})
          _ (reset! browser-atom b)
          _ (swap! observations assoc "browserConnected" (.isConnected b))
          ctx (.newContext b #js {:viewport #js {:width 1440 :height 1000} :deviceScaleFactor 1})
          _ (reset! context-atom ctx)
          _ (.start (.-tracing ctx) #js {:screenshots true :snapshots true :sources true})
          _ (reset! trace-started true)
          pg (.newPage ctx)]
    (reset! page-atom pg)
    (.on pg "pageerror" (fn [e] (swap! page-errors conj (.-message e))))
    pg))

(defn- run-journey-steps! [{:keys [step source-sha expected-sha artifacts port base static-flags state]}]
  (let [{:keys [server-atom server-out ui-flags observations page-errors]} state
        rec (.join path artifacts "record.json")]
    (p/let [_ (step "Verify read-only mounted candidate source files"
                    (fn []
                      (assert! (= source-sha expected-sha) (str "Candidate source digest mismatch: " source-sha))
                      (swap! observations assoc "sourceIntegrityVerified" true)))
            srv (cand/launch-candidate {:candidate candidate-dir :out root-dir :port port
                                        :env {"LOYLY_DATA" rec "LOYLY_DATA_FILE" rec}})
            _ (do (reset! server-atom srv)
                  (.on (.-stdout srv) "data" #(swap! server-out str %))
                  (.on (.-stderr srv) "data" #(swap! server-out str %)))
            _ (step "Launch fresh candidate server with isolated record"
                    #(cand/wait-for-http @server-atom base server-out))
            pg (launch-browser-page! state)
            _ (step "Open the schedule and inspect free Tuesday room 8 slot"
                    #(open-and-inspect-slot {:pg pg :base base :artifacts artifacts
                                             :static-flags static-flags :ui-flags ui-flags
                                             :observations observations}))
            _ (step "Submit the native booking form as apartment 12"
                    #(let [flags @ui-flags]
                       (if (:affordance-ui flags)
                         (submit-affordance-form {:pg pg :base base :observations observations})
                         (submit-legacy-form {:pg pg :flags flags :observations observations}))))]
      (step "Inspect holding, schedule, posted list, heater and billing views"
            #(let [flags @ui-flags]
               (if (:affordance-ui flags)
                 (verify-affordance-views {:pg pg :base base :artifacts artifacts
                                           :observations observations :page-errors page-errors})
                 (verify-legacy-views {:pg pg :base base :artifacts artifacts
                                       :flags flags :observations observations
                                       :page-errors page-errors})))))))

(defn- cleanup-journey! [{:keys [trace-started context-atom browser-atom server-atom observations]} artifacts]
  (p/let [_ (when (and @trace-started @context-atom)
              (p/catch (.stop (.-tracing @context-atom) #js {:path (.join path artifacts "trace.zip")})
                       (fn [e] (swap! observations assoc "traceError" (.-message e)))))
          _ (when @browser-atom
              (p/catch (.close @browser-atom) (fn [_] nil)))]
    (cand/stop-server! @server-atom)))

(defn- attach-journey-artifacts! [artifacts attachments]
  (p/loop [items [["before.png" "Before booking screenshot" "image/png"]
                  ["after.png" "After booking screenshot" "image/png"]
                  ["failure.png" "Failure screenshot" "image/png"]
                  ["trace.zip" "Playwright trace" "application/vnd.allure.playwright-trace"]]]
    (when-let [[fname lbl mime] (first items)]
      (p/let [_ (p/catch (add-attachment! {:artifacts artifacts :allure root-dir
                                           :attachments-atom attachments :file-name fname
                                           :label lbl :mime mime})
                         (fn [_] nil))]
        (p/recur (rest items))))))

(defn- write-browser-report! [{:keys [config uuid started candidate-sha artifacts state status-atom message-atom steps attachments]}]
  (p/let [_ (attach-journey-artifacts! artifacts attachments)
          _ (cand/write-json-file! (.join path artifacts "observations.json") @(:observations state))
          _ (cand/write-allure-result!
             root-dir
             {:uuid uuid
              :name "Browser booking journey: standing slot appears in all three views"
              :full-name "Löyly Pi supplemental browser probe / item-01-003"
              :lifecycle "pre-production" :technique "ui-ux" :tool "Playwright"
              :status @status-atom :message @message-atom :start started :stop (js/Date.now)
              :labels [{"name" "feature" "value" (or (get config "feature") "Booking core")}
                       {"name" "story" "value" "Browser booking journey"}
                       {"name" "tag" "value" "@item-01-003"}]
              :parameters [{"name" "candidate_sha256" "value" candidate-sha}]
              :steps @steps :attachments @attachments})]
    (println (js/JSON.stringify (clj->js {"status" @status-atom "message" @message-atom
                                          "uuid" uuid "observations" @(:observations state)}) nil 2))
    (when (not= "passed" @status-atom)
      (set! (.-exitCode js/process) 1))))

(defn -main [& _]
  (let [uuid (.randomUUID crypto)
        started (js/Date.now)
        artifacts (.join path root-dir "artifacts")
        {:keys [steps step]} (cand/make-stepper)
        attachments (atom [])
        state {:server-atom (atom nil) :server-out (atom "") :browser-atom (atom nil)
               :context-atom (atom nil) :page-atom (atom nil) :trace-started (atom false)
               :ui-flags (atom {:current-ui false :linked-schedule false})
               :page-errors (atom [])
               :observations (atom {"browser" "Chromium via Playwright core"
                                    "isolation" "Container/VM; candidate and worker mounted read-only; isolated record under /out"
                                    "checks" {}})}
        status-atom (atom "broken")
        message-atom (atom "Probe did not complete.")]
    (p/let [config (cand/read-json-file (.join path root-dir "config.json"))
            _ (.mkdir fsp artifacts #js {:recursive true})
            source-sha (cand/tree-digest candidate-dir "impl")
            candidate-sha (get config "candidate_sha256")
            static-flags (detect-static-ui-flags)
            _ (swap! (:observations state) assoc "candidateSha256" candidate-sha "sourceFilesSha256" source-sha)
            port (+ 33000 (js/Math.floor (* (js/Math.random) 20000)))
            _ (p/finally
               (p/catch
                (p/do (run-journey-steps! {:step step :source-sha source-sha
                                           :expected-sha (get config "source_files_sha256")
                                           :artifacts artifacts :port port
                                           :base (str "http://127.0.0.1:" port)
                                           :static-flags static-flags :state state})
                      (reset! status-atom "passed")
                      (reset! message-atom "Fresh copied candidate passed the browser booking journey: free slot, native form confirmation, persisted holding, and all three derived views."))
                (fn [err]
                  (reset! status-atom "failed")
                  (let [msg (or (.-stack err) (str err))]
                    (reset! message-atom msg)
                    (swap! (:observations state) assoc "error" msg))
                  (when @(:page-atom state)
                    (p/catch (.screenshot @(:page-atom state) #js {:path (.join path artifacts "failure.png") :fullPage true})
                             (fn [_] nil)))))
               #(cleanup-journey! state artifacts))]
      (write-browser-report! {:config config :uuid uuid :started started :candidate-sha candidate-sha
                              :artifacts artifacts :state state :status-atom status-atom
                              :message-atom message-atom :steps steps :attachments attachments}))))
