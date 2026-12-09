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

(defn- add-attachment! [artifacts allure attachments-atom file-name label mime]
  (let [ext (last (str/split file-name #"\."))
        src (str (.randomUUID crypto) "-attachment." ext)]
    (p/let [_ (.copyFile fsp (.join path artifacts file-name) (.join path allure src))]
      (swap! attachments-atom conj {"name" label "source" src "type" mime}))))

(defn- inspect-ui-views [page base {:keys [linked-schedule current-ui server-rendered ui-variant modern]}]
  (cond
    linked-schedule
    (p/loop [routes [["posted-list" true] ["heater-schedule" false] ["billing-signals" true]]]
      (when-let [[route needs-hh?] (first routes)]
        (p/let [_ (.goto page (str base "/" route))
                txt (.innerText (.locator page "main"))]
          (assert! (and (str/includes? txt "17:00")
                        (or (not needs-hh?) (str/includes? txt "Apartment 12")))
                   (str route " does not show the holding"))
          (p/recur (rest routes)))))

    current-ui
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
            (p/recur (rest rem-cards))))))

    server-rendered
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
        (assert! (and (str/includes? txt "Apartment 12")
                      (str/includes? txt "17:00")
                      (str/includes? txt "Posted slot list")
                      (str/includes? txt "Heater schedule")
                      (str/includes? txt "Invoicing signals"))
                 "Derived views are not visible together")))

    modern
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
            (p/recur (rest vnames))))))

    :else
    (let [ops (.locator page "#operations")]
      (p/let [_ (.click (.locator (.nth (.locator ops "details") 1) "summary"))
              _ (.click (.locator (.nth (.locator ops "details") 2) "summary"))
              txt (.innerText ops)]
        (assert! (str/includes? txt "Apartment 12") "Posted or billing view does not name apartment 12")
        (assert! (str/includes? txt "17:00–18:30") "Heater window missing from expanded UI")))))

(defn- booking-response? [r]
  (and (str/ends-with? (.url r) "/api/bookings")
       (= "POST" (.method (.request r)))))

(defn -main [& _]
  (let [uuid (.randomUUID crypto)
        started (js/Date.now)
        artifacts (.join path root-dir "artifacts")
        {:keys [steps step]} (cand/make-stepper)
        attachments (atom [])
        server-atom (atom nil)
        server-out (atom "")
        browser-atom (atom nil)
        context-atom (atom nil)
        page-atom (atom nil)
        trace-started (atom false)
        status-atom (atom "broken")
        message-atom (atom "Probe did not complete.")
        ui-flags (atom {:current-ui false :linked-schedule false})
        observations (atom {"browser" "Chromium via Playwright core"
                            "isolation" "Container/VM; candidate and worker mounted read-only; isolated record under /out"
                            "checks" {}})]
    (p/let [config (cand/read-json-file (.join path root-dir "config.json"))
            _ (.mkdir fsp artifacts #js {:recursive true})
            source-sha (cand/tree-digest candidate-dir "impl")
            expected-sha (get config "source_files_sha256")
            candidate-sha (get config "candidate_sha256")
            ui-variant (.existsSync fs (.join path candidate-dir "ui.mjs"))
            server-rendered (or ui-variant (.existsSync fs (.join path candidate-dir "web.mjs")))
            modern (if (and (not server-rendered) (.existsSync fs (.join path candidate-dir "contract.json")))
                     (p/let [c (cand/read-json-file (.join path candidate-dir "contract.json"))]
                       (= "/api/bookings" (get-in c ["request" "path"])))
                     false)
            _ (swap! observations assoc "candidateSha256" candidate-sha "sourceFilesSha256" source-sha)
            port (+ 33000 (js/Math.floor (* (js/Math.random) 20000)))
            base (str "http://127.0.0.1:" port)
            page-errors (atom [])
            _ (p/finally
               (p/catch
                (p/let [_ (step "Verify read-only mounted candidate source files"
                                (fn []
                                  (assert! (= source-sha expected-sha) (str "Candidate source digest mismatch: " source-sha))
                                  (swap! observations assoc "sourceIntegrityVerified" true)))
                        rec (.join path artifacts "record.json")
                        srv (cand/launch-candidate
                             {:candidate candidate-dir :out root-dir :port port
                              :env {"LOYLY_DATA" rec "LOYLY_DATA_FILE" rec}})
                        _ (do (reset! server-atom srv)
                              (.on (.-stdout srv) "data" (fn [chunk] (swap! server-out str chunk)))
                              (.on (.-stderr srv) "data" (fn [chunk] (swap! server-out str chunk))))
                        _ (step "Launch fresh candidate server with isolated record"
                                (fn [] (cand/wait-for-http @server-atom base server-out)))
                        b (.launch (.-chromium pw)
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
                        pg (.newPage ctx)
                        _ (reset! page-atom pg)
                        _ (.on pg "pageerror" (fn [e] (swap! page-errors conj (.-message e))))
                        _ (step "Open the schedule and inspect free Tuesday room 8 slot"
                                (fn []
                                  (p/let [_ (.goto pg base #js {:waitUntil "networkidle"})
                                          title (.title pg)
                                          _ (assert! (str/includes? title "Löyly") "Unexpected page title")
                                          aff-cnt (.count (.locator pg "form[toolname=\"requestStandingSlot\"]"))
                                          cur-cnt (.count (.locator pg "#request-dialog"))
                                          linked-cnt (.count (.getByRole pg "link" #js {:name "Book pukuhuone 8 Tuesday 17:00"}))
                                          aff-ui (>= aff-cnt 1)
                                          cur-ui (and (not aff-ui) (= 1 cur-cnt))
                                          linked (and (not aff-ui) (= 1 linked-cnt))
                                          _ (reset! ui-flags {:affordance-ui aff-ui :current-ui cur-ui :linked-schedule linked})]
                                    (when-not aff-ui
                                      (p/let [free (cond
                                                     cur-ui (.locator pg "button.slot[data-day=\"Tuesday\"][data-start=\"17:00\"]")
                                                     linked (.getByRole pg "link" #js {:name "Book pukuhuone 8 Tuesday 17:00"})
                                                     server-rendered (.getByRole pg "link" #js {:name (if ui-variant
                                                                                                        #"Choose pukuhuone 8, Tuesday at 17:00"
                                                                                                        #"Request pukuhuone 8, Tuesday, 17:00")})
                                                     modern (.locator pg "button.slot[data-slot=\"ph8|Tuesday|17:00\"]")
                                                     :else (.getByRole pg "link" #js {:name "Request Tuesday 17:00 in Pukuhuone 8"}))
                                              cnt (.count free)]
                                        (assert! (= 1 cnt) "Expected one free room 8 Tuesday 17:00 slot")))
                                    (swap! observations assoc-in ["checks" "initialFreeSlot"] true)
                                    (.screenshot pg #js {:path (.join path artifacts "before.png") :fullPage true}))))
                        _ (step "Submit the native booking form as apartment 12"
                                (fn []
                                  (let [{:keys [affordance-ui current-ui linked-schedule]} @ui-flags]
                                    (if affordance-ui
                                      (let [form (.first (.locator pg "form[toolname=\"requestStandingSlot\"]"))]
                                        (p/let [_ (.fill (.getByLabel form "Apartment") "12")
                                                dr (.getByLabel form "Dressing room")
                                                dr-tag (.evaluate dr (js/Function. "el" "return el.tagName.toLowerCase()"))
                                                _ (if (= dr-tag "select")
                                                    (.selectOption dr #js {:label #"8"})
                                                    (.fill dr "pukuhuone 8"))
                                                day (.getByLabel form "Day")
                                                day-tag (.evaluate day (js/Function. "el" "return el.tagName.toLowerCase()"))
                                                _ (if (= day-tag "select")
                                                    (p/catch (.selectOption day "tuesday")
                                                             (fn [_] (.selectOption day "Tuesday")))
                                                    (.fill day "tuesday"))
                                                _ (.fill (.getByLabel form "Start") "17:00")
                                                _ (.click (.getByRole form "button" #js {:name #"Request"}))
                                                _ (.waitForLoadState pg "networkidle")
                                                views (cand/read-derived-views base)
                                                _ (doseq [k ["postedList" "heaterSchedule" "invoicingSignals"]]
                                                    (assert! (= 1 (count (get views k))) (str "Affordance booking missing derived view " k)))
                                                 body-txt (.innerText (.locator pg "body"))]
                                           (assert! (and (str/includes? body-txt "12")
                                                         (str/includes? body-txt "17:00"))
                                                    "Affordance UI did not render confirmed booking")
                                           (swap! observations assoc-in ["checks" "formConfirmation"] true)))
                                      (let [sel (fn [nm]
                                                  (cond
                                                    current-ui (.locator pg (str "#request-form [name=\"" nm "\"]"))
                                                    linked-schedule (.locator pg (str "form[action=\"/bookings\"] [name=\"" nm "\"]"))
                                                    server-rendered (.locator pg (str "[name=\"" nm "\"]"))
                                                    :else (.locator pg (str "#" nm))))
                                            target (cond
                                                     current-ui (.locator pg "button.slot[data-day=\"Tuesday\"][data-start=\"17:00\"]")
                                                     linked-schedule (.getByRole pg "link" #js {:name "Book pukuhuone 8 Tuesday 17:00"})
                                                     server-rendered (.getByRole pg "link" #js {:name (if ui-variant
                                                                                                        #"Choose pukuhuone 8, Tuesday at 17:00"
                                                                                                        #"Request pukuhuone 8, Tuesday, 17:00")})
                                                     modern (.locator pg "button.slot[data-slot=\"ph8|Tuesday|17:00\"]")
                                                     :else (.getByRole pg "link" #js {:name "Request Tuesday 17:00 in Pukuhuone 8"}))]
                                        (p/let [_ (.click target)
                                                rv (.inputValue (sel "resource"))
                                                wv (.inputValue (sel "weekday"))
                                                sv (.inputValue (sel "start"))
                                                _ (assert! (= rv (if (and server-rendered (not ui-variant)) "pukuhuone 8" "ph8")) "Room selection failed")
                                                _ (assert! (= wv "Tuesday") "Weekday selection failed")
                                                _ (assert! (= sv "17:00") "Start selection failed")
                                                _ (cond
                                                    linked-schedule
                                                    (p/let [_ (.fill (sel "household") "12")
                                                            [nav _] (p/all [(.waitForNavigation pg)
                                                                            (.click (.getByRole pg "button" #js {:name #"Confirm standing slot"}))])
                                                            st (when nav (.status nav))
                                                            sc (.count (.getByRole pg "status"))]
                                                      (assert! (= 200 st) (str "Booking form status " st))
                                                      (assert! (= 1 sc) "Confirmation notice missing"))

                                                    current-ui
                                                    (p/let [[resp _] (p/all [(.waitForResponse pg booking-response?)
                                                                             (.click (.locator pg "#submit-request"))])
                                                            _ (assert! (= 201 (.status resp)) "Booking form did not confirm over HTTP")
                                                            _ (.waitFor (.locator pg "#notice:not([hidden])"))
                                                            txt (.innerText (.locator pg "#notice"))]
                                                      (assert! (str/includes? txt "Confirmed") "Confirmation notice missing"))

                                                    server-rendered
                                                    (p/let [_ (when ui-variant (.fill (.first (.locator pg "[name=\"household\"]")) "12"))
                                                            [nav _] (p/all [(.waitForNavigation pg)
                                                                            (.click (.getByRole pg "button" #js {:name #"Request standing slot"}))])
                                                            st (when nav (.status nav))
                                                            sc (.count (.getByRole pg "status"))]
                                                      (assert! (or (= 200 st) (= 201 st)) (str "Booking form status " st))
                                                      (assert! (= 1 sc) "Confirmation notice missing"))

                                                    modern
                                                    (p/let [[resp _] (p/all [(.waitForResponse pg booking-response?)
                                                                             (.click (.getByRole pg "button" #js {:name #"Confirm standing slot"}))])
                                                            _ (assert! (= 201 (.status resp)) "Booking form did not confirm over HTTP")
                                                            txt (.innerText (.locator pg "#request-result"))]
                                                      (assert! (str/includes? txt "Confirmed") "Confirmation notice missing"))

                                                    :else
                                                    (p/let [[nav _] (p/all [(.waitForNavigation pg)
                                                                            (.click (.getByRole pg "button" #js {:name #"Request standing slot"}))])
                                                            st (when nav (.status nav))
                                                            sc (.count (.getByText (.getByRole pg "status") "All set"))]
                                                      (assert! (= 200 st) (str "Booking form status " st))
                                                      (assert! (= 1 sc) "Confirmation notice missing")))]
                                          (swap! observations assoc-in ["checks" "formConfirmation"] true)))))))
                        _ (step "Inspect holding, schedule, posted list, heater and billing views"
                                (fn []
                                  (let [{:keys [affordance-ui current-ui linked-schedule]} @ui-flags
                                        fetcher (fn [url]
                                                  (p/let [r (.get (.-request pg) url)]
                                                    #js {:ok (.ok r) :status (.status r) :json (fn [] (.json r)) :text (fn [] (.text r))}))]
                                    (if affordance-ui
                                      (p/let [_ (.reload pg #js {:waitUntil "networkidle"})
                                              body-txt (.innerText (.locator pg "body"))
                                              _ (assert! (and (str/includes? body-txt "12")
                                                              (str/includes? body-txt "17:00"))
                                                         "Affordance UI lost booking after reload")
                                              api (cand/discover-candidate-api base fetcher)
                                              sres (.get (.-request pg) (str base (:schedule-path api)))
                                              sched (p/then (.json sres) js->clj)
                                              res-id (cand/discover-booking-resource base "8" fetcher)
                                              slot (cand/find-slot-in-schedule sched res-id "Tuesday" "17:00")
                                              slot-hh (str (or (get slot "household") (get slot "apartment") ""))
                                              _ (assert! (and (= "held" (str/lower-case (str (or (get slot "status") (get slot "state") ""))))
                                                              (= "12" slot-hh))
                                                         (str "Schedule mismatch: " (js/JSON.stringify (clj->js slot))))
                                              views (cand/read-derived-views base fetcher)
                                              _ (assert! (and (= 1 (count (get views "postedList")))
                                                              (= 1 (count (get views "heaterSchedule")))
                                                              (= 1 (count (get views "invoicingSignals"))))
                                                         (str "Derived view counts: " (js/JSON.stringify (clj->js views))))
                                              posted-hh (str (or (get-in views ["postedList" 0 "household"])
                                                                 (get-in views ["postedList" 0 "apartment"]) ""))
                                              billing-payer (str (or (get-in views ["invoicingSignals" 0 "payer"])
                                                                     (get-in views ["invoicingSignals" 0 "household"])
                                                                     (get-in views ["invoicingSignals" 0 "apartment"]) ""))
                                              _ (assert! (= "12" posted-hh) "Posted list household mismatch")
                                              _ (assert! (= "12" billing-payer) "Billing payer mismatch")]
                                        (swap! observations assoc-in ["checks" "scheduleSlot"] slot)
                                        (swap! observations assoc-in ["checks" "derivedViewCounts"]
                                               (into {} (map (fn [[k v]] [k (count v)]) views)))
                                        (swap! observations assoc-in ["checks" "affordanceUiVerified"] true)
                                        (swap! observations assoc-in ["checks" "pageErrors"] @page-errors)
                                        (assert! (empty? @page-errors) (str "Browser page errors: " (str/join "; " @page-errors)))
                                        (.screenshot pg #js {:path (.join path artifacts "after.png") :fullPage true}))
                                      (p/let [_ (cond
                                                  linked-schedule (.goto pg (str base "/holdings?household=12"))
                                                  current-ui (.click (.locator pg "[data-page=\"holdings\"]"))
                                                  server-rendered (.goto pg (if ui-variant (str base "/?household=12") (str base "/my-slots?household=12")))
                                                  modern (.click (.locator pg "[data-tab=\"mine\"]")))
                                              holdings (cond
                                                         linked-schedule (.locator pg ".holdings .holding")
                                                         current-ui (.locator pg "#all-holdings .holding-item")
                                                         server-rendered (.locator pg (if ui-variant ".holdings table tbody tr" ".booking-card"))
                                                         modern (.locator pg "#my-bookings .booking-card")
                                                         :else (.locator pg "#holdings .holding-card"))
                                              hc (.count holdings)
                                              _ (assert! (= 1 hc) "Expected one standing holding card")
                                              ht (.innerText holdings)
                                              _ (assert! (str/includes? ht "Tuesday") "Holding weekday missing")
                                              _ (assert! (str/includes? ht "17:00") "Holding time missing")
                                              api (cand/discover-candidate-api base fetcher)
                                              sres (.get (.-request pg) (str base (:schedule-path api)))
                                              sched (p/then (.json sres) js->clj)
                                              res-id (cand/discover-booking-resource base "8" fetcher)
                                              slot (cand/find-slot-in-schedule sched res-id "Tuesday" "17:00")
                                              _ (assert! (and (= "held" (str/lower-case (str (or (get slot "status") (get slot "state") ""))))
                                                              (= "12" (get slot "household")))
                                                         (str "Schedule mismatch: " (js/JSON.stringify (clj->js slot))))
                                              views (cand/read-derived-views base fetcher)
                                              _ (assert! (and (= 1 (count (get views "postedList")))
                                                              (= 1 (count (get views "heaterSchedule")))
                                                              (= 1 (count (get views "invoicingSignals"))))
                                                         (str "Derived view counts: " (js/JSON.stringify (clj->js views))))
                                              _ (assert! (= "12" (get-in views ["postedList" 0 "household"])) "Posted list household mismatch")
                                              _ (assert! (= "12" (get-in views ["invoicingSignals" 0 "payer"])) "Billing payer mismatch")
                                              _ (inspect-ui-views pg base {:linked-schedule linked-schedule
                                                                           :current-ui current-ui
                                                                           :server-rendered server-rendered
                                                                           :ui-variant ui-variant
                                                                           :modern modern})]
                                        (swap! observations assoc-in ["checks" "scheduleSlot"] slot)
                                        (swap! observations assoc-in ["checks" "derivedViewCounts"]
                                               (into {} (map (fn [[k v]] [k (count v)]) views)))
                                        (swap! observations assoc-in ["checks" "expandedDerivedViewsVisible"] true)
                                        (swap! observations assoc-in ["checks" "pageErrors"] @page-errors)
                                        (assert! (empty? @page-errors) (str "Browser page errors: " (str/join "; " @page-errors)))
                                        (.screenshot pg #js {:path (.join path artifacts "after.png") :fullPage true}))))))]
                  (reset! status-atom "passed")
                  (reset! message-atom "Fresh copied candidate passed the browser booking journey: free slot, native form confirmation, persisted holding, and all three derived views."))
                (fn [err]
                  (reset! status-atom "failed")
                  (let [msg (or (.-stack err) (str err))]
                    (reset! message-atom msg)
                    (swap! observations assoc "error" msg))
                  (when @page-atom
                    (p/catch (.screenshot @page-atom #js {:path (.join path artifacts "failure.png") :fullPage true})
                             (fn [_] nil)))))
               (fn []
                 (p/let [_ (when (and @trace-started @context-atom)
                             (p/catch (.stop (.-tracing @context-atom) #js {:path (.join path artifacts "trace.zip")})
                                      (fn [e] (swap! observations assoc "traceError" (.-message e)))))
                         _ (when @browser-atom
                             (p/catch (.close @browser-atom) (fn [_] nil)))]
                   (cand/stop-server! @server-atom))))
            _ (p/loop [items [["before.png" "Before booking screenshot" "image/png"]
                              ["after.png" "After booking screenshot" "image/png"]
                              ["failure.png" "Failure screenshot" "image/png"]
                              ["trace.zip" "Playwright trace" "application/vnd.allure.playwright-trace"]]]
                (when-let [[fname lbl mime] (first items)]
                  (p/let [_ (p/catch (add-attachment! artifacts root-dir attachments fname lbl mime) (fn [_] nil))]
                    (p/recur (rest items)))))
            _ (cand/write-json-file! (.join path artifacts "observations.json") @observations)
            _ (cand/write-allure-result!
               root-dir
               {:uuid uuid
                :name "Browser booking journey: standing slot appears in all three views"
                :full-name "Löyly Pi supplemental browser probe / item-01-003"
                :lifecycle "pre-production"
                :technique "ui-ux"
                :tool "Playwright"
                :status @status-atom
                :message @message-atom
                :start started
                :stop (js/Date.now)
                :labels [{"name" "feature" "value" (or (get config "feature") "Booking core")}
                         {"name" "story" "value" "Browser booking journey"}
                         {"name" "tag" "value" "@item-01-003"}]
                :parameters [{"name" "candidate_sha256" "value" candidate-sha}]
                :steps @steps
                :attachments @attachments})]
      (println (js/JSON.stringify (clj->js {"status" @status-atom "message" @message-atom
                                            "uuid" uuid "observations" @observations}) nil 2))
      (when (not= "passed" @status-atom)
        (set! (.-exitCode js/process) 1)))))
