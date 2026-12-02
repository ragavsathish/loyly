(ns loyly.probes.common
  "Shared container probe runtime helpers for loyly.probes.* (.cljs under nbb)."
  (:require ["node-html-parser" :as nhp]
            ["node:child_process" :as cp]
            ["node:crypto" :as crypto]
            ["node:fs" :as fs]
            ["node:timers/promises" :as timers]
            [clojure.string :as str]
            [promesa.core :as p]))

(defn emit-json!
  "Print a Clojure map as a single-line JSON object to stdout."
  [m]
  (println (js/JSON.stringify (clj->js m))))

(defn wait-ready
  "Poll `url` until HTTP 200 or `timeout-ms` elapses; returns body string."
  [url timeout-ms]
  (let [deadline (+ (js/Date.now) timeout-ms)]
    (p/loop []
      (if (>= (js/Date.now) deadline)
        (throw (js/Error. (str "server not ready at " url)))
        (p/let [body (p/catch
                      (p/let [r (js/fetch url)]
                        (when (= 200 (.-status r))
                          (.text r)))
                      (fn [_] nil))]
          (if (some? body)
            body
            (p/do (.setTimeout timers 100)
                  (p/recur))))))))

(defn start-app
  "Spawn candidate start.sh on `port` with LOYLY_DATA / LOYLY_DATA_FILE pointing to `data-file`."
  ([script-path port data-file] (start-app script-path port data-file {}))
  ([script-path port data-file {:keys [stdio extra-env] :or {stdio "ignore"}}]
   (let [env (js/Object.assign #js {} (.-env js/process)
                               #js {:LOYLY_DATA data-file :LOYLY_DATA_FILE data-file}
                               (clj->js (or extra-env {})))]
     (.spawn cp script-path #js [(str port)]
             #js {:env env :stdio (clj->js stdio)}))))

(defn stop-app!
  "Gracefully stop spawned child process via SIGTERM then SIGKILL."
  ([proc] (stop-app! proc 3000))
  ([proc grace-ms]
   (if (or (nil? proc) (some? (.-exitCode proc)))
     (p/resolved nil)
     (js/Promise.
      (fn [resolve]
        (let [done (atom false)
              fin (fn [] (when (compare-and-set! done false true) (resolve nil)))]
          (.once proc "exit" fin)
          (try (.kill proc "SIGTERM") (catch :default _ nil))
          (js/setTimeout
           (fn []
             (try (.kill proc "SIGKILL") (catch :default _ nil))
             (fin))
           grace-ms)))))))

(defn parse-form
  "Discover primary POST HTML form using node-html-parser (preserves hidden input values)."
  [html]
  (let [dom (.parse nhp (str (or html "")))
        forms (array-seq (.querySelectorAll dom "form"))
        form (or (some #(when (= "post" (str/lower-case (or (.getAttribute % "method") ""))) %) forms)
                 (first forms))]
    (when form
      (let [act (or (.getAttribute form "action") "/")
            skip #{"submit" "button" "reset" "checkbox" "radio"}
            inputs (->> (array-seq (.querySelectorAll form "input"))
                        (keep (fn [el]
                                (let [nm (.getAttribute el "name")
                                      tp (str/lower-case (or (.getAttribute el "type") "text"))
                                      val (or (.getAttribute el "value") "")]
                                  (when (and nm (not (contains? skip tp)))
                                    {:name nm :type tp :value val}))))
                        vec)
            selects (->> (array-seq (.querySelectorAll form "select"))
                         (keep (fn [sel]
                                 (when-let [nm (.getAttribute sel "name")]
                                   {:name nm
                                    :opts (->> (array-seq (.querySelectorAll sel "option"))
                                               (keep #(.getAttribute % "value"))
                                               (remove str/blank?)
                                               vec)})))
                         vec)]
        {:action act :inputs inputs :selects selects}))))

(defn marker-input-name
  "Choose the single text input that should receive a persistence probe marker."
  [inputs]
  (let [non-hidden (remove #(= (:type %) "hidden") inputs)
        text-like (filter #(contains? #{"text" "search" "email" ""} (:type %)) non-hidden)]
    (:name (or (first (filter #(str/blank? (:value %)) text-like))
               (first text-like)
               (first non-hidden)))))

(defn build-body
  "Build application/x-www-form-urlencoded payload for discovered form `f`."
  [f marker seed]
  (let [params (js/URLSearchParams.)
        target (marker-input-name (:inputs f))]
    (doseq [{:keys [name type value]} (:inputs f)]
      (.set params name (cond
                          (= name target) marker
                          (not (str/blank? value)) value
                          (= type "time") "17:00"
                          :else marker)))
    (doseq [[idx {:keys [name opts]}] (map-indexed vector (:selects f))]
      (when (seq opts)
        (.set params name (nth opts (mod (+ seed idx) (count opts))))))
    (.toString params)))

(defn resolve-booking-form
  "Resolve @booking-form submission target and urlencoded body using node-html-parser DOM."
  [html req-body]
  (let [dom (.parse nhp (str (or html "")))
        forms (array-seq (.querySelectorAll dom "form"))
        post? #(= "post" (str/lower-case (or (.getAttribute % "method") "")))
        has-action? #(boolean (.getAttribute % "action"))
        has-select? #(boolean (.querySelector % "select"))
        form (or (first (filter #(and (post? %) (has-action? %) (has-select? %)) forms))
                 (first (filter #(and (post? %) (has-action? %)) forms))
                 (first (filter has-action? forms))
                 (first forms))
        action (or (when form (.getAttribute form "action")) "/bookings")
        scope (or form dom)
        selects (mapv (fn [sel]
                        {:name (.getAttribute sel "name")
                         :options (mapv (fn [opt]
                                         (let [txt (str/trim (or (.-text opt) ""))]
                                           {:value (or (.getAttribute opt "value") txt)
                                            :text txt}))
                                        (array-seq (.querySelectorAll sel "option")))})
                      (filter #(.getAttribute % "name") (array-seq (.querySelectorAll scope "select"))))
        input-els (vec (keep (fn [el]
                               (when-let [nm (.getAttribute el "name")]
                                 {:name nm :value (or (.getAttribute el "value") "")}))
                             (array-seq (.querySelectorAll scope "input"))))
        inputs (mapv :name input-els)
        in-params (js/URLSearchParams. (str req-body))
        out-params (js/URLSearchParams.)]
    (doseq [pair (js/Array.from (.entries in-params))]
      (let [k (aget pair 0)
            v (aget pair 1)]
        (if-let [[_ room-num] (re-matches #"^@room:(\d+)$" v)]
          (let [re (js/RegExp. (str "\\b" room-num "\\b"))
                hit (some (fn [{:keys [name options]}]
                            (when-let [o (some #(when (or (.test re (:value %)) (.test re (:text %))) %) options)]
                              [name (:value o)]))
                          selects)
                inp-hit (when-not hit
                          (when-let [inp (some #(when (re-matches #"(?i)(dressing[-_]?room|resource|room)" (:name %)) %)
                                               input-els)]
                            [(:name inp)
                             (if (re-find #"\d+" (:value inp))
                               (str/replace (:value inp) #"\d+" room-num)
                               room-num)]))]
            (if-let [resolved (or hit inp-hit)]
              (.set out-params (first resolved) (second resolved))
              (.set out-params k room-num)))
          (let [vl (str/lower-case v)
                hit (some (fn [{:keys [name options]}]
                            (when-let [o (some #(when (or (= vl (str/lower-case (:value %)))
                                                          (= vl (str/lower-case (:text %)))) %)
                                               options)]
                              [name (:value o)]))
                          selects)]
            (if hit
              (.set out-params (first hit) (second hit))
              (let [ih (or (some #(when (= (str/lower-case %) (str/lower-case k)) %) inputs)
                           (first inputs))]
                (.set out-params (or ih k) v)))))))
    {:path action :body (.toString out-params)}))

(defn with-finally
  "Await `cleanup-fn` (including async promises) after `prom` settles, preserving value or error."
  [prom cleanup-fn]
  (-> prom
      (p/then (fn [v] (p/then (cleanup-fn) (fn [_] v))))
      (p/catch (fn [e] (p/then (cleanup-fn) (fn [_] (throw e)))))))

(defn rss-kb
  "Read VmRSS in kB from /proc/<pid>/status (0 on error)."
  [pid]
  (try
    (let [txt (.readFileSync fs (str "/proc/" pid "/status") "utf8")
          m (.match txt (js/RegExp. "^VmRSS:\\s*(\\d+)" "m"))]
      (if m (js/Number (aget m 1)) 0))
    (catch :default _ 0)))

(defn proc-field
  "Extract a named field from /proc/<pid-or-self>/status."
  [status-text field]
  (let [re (js/RegExp. (str "^" field ":\\s*(.+)$") "m")
        m (.match status-text re)]
    (if m (str/trim (aget m 1)) "")))

(defn sha256-hex [data]
  (-> (.createHash crypto "sha256") (.update data) (.digest "hex")))

(defn normalize-body [txt]
  (-> (str txt)
      (.replace (js/RegExp. "\\d{4}-\\d{2}-\\d{2}T[0-9:.Z+-]+" "g") "<TS>")
      (.replace (js/RegExp. "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}" "gi") "<UUID>")
      (.replace (js/RegExp. "\\b([a-z]{1,4})-[0-9a-f]{8}\\b" "gi") "$1-<ID>")))

(defn snap-http
  "Execute canonical differential HTTP snapshot sequence against `base`."
  [base]
  (let [qs [["GET" "/" nil]
            ["GET" "/nonexistent-tap-probe" nil]
            ["POST" "/bookings" "{bad"]]]
    (p/loop [rem-qs qs acc []]
      (if-let [[method pt body] (first rem-qs)]
        (let [opts (cond-> {:method method :headers (if body {"content-type" "application/json"} {})}
                     body (assoc :body body))]
          (p/let [r (js/fetch (str base pt) (clj->js opts))
                  txt (.text r)
                  ct (str/trim (first (str/split (or (.get (.-headers r) "content-type") "") #";")))]
            (p/recur (rest rem-qs)
                     (conj acc {"method" method "path" pt "status" (.-status r)
                                "ct" ct "sha256" (sha256-hex (normalize-body txt))}))))
        acc))))
