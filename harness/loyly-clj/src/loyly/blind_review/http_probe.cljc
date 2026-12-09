(ns loyly.blind-review.http-probe
  "HTTP form resolution and candidate acceptance probe for loyly.blind-review (.cljc)."
  (:require [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]
            #?@(:clj [[babashka.http-client :as http]
                      [babashka.process :as p]
                      [hickory.core :as hickory]
                      [hickory.select :as hsel]]))
  #?(:clj (:import [java.net ServerSocket])))

#?(:clj
   (defn- hickory-text [node]
     (cond
       (string? node) node
       (map? node) (apply str (map hickory-text (:content node)))
       :else "")))

#?(:clj
   (defn- select-primary-form [forms]
     (let [post? #(= "post" (str/lower-case (or (get-in % [:attrs :method]) "")))
           has-action? #(some? (get-in % [:attrs :action]))
           has-select? #(boolean (seq (hsel/select (hsel/tag :select) %)))]
       (or (first (filter #(and (post? %) (has-action? %) (has-select? %)) forms))
           (first (filter #(and (post? %) (has-action? %)) forms))
           (first (filter has-action? forms))
           (first forms)))))

#?(:clj
   (defn- extract-selects [scope]
     (vec (for [sel (hsel/select (hsel/tag :select) scope)
                :let [nm (get-in sel [:attrs :name])]
                :when nm]
            {:name nm
             :options (vec (for [opt (hsel/select (hsel/tag :option) sel)
                                 :let [txt (str/trim (hickory-text opt))]]
                             {:value (or (get-in opt [:attrs :value]) txt) :text txt}))}))))

#?(:clj
   (defn- extract-inputs [scope]
     (vec (for [inp (hsel/select (hsel/tag :input) scope)
                :let [nm (get-in inp [:attrs :name])]
                :when nm]
            {:name nm :value (or (get-in inp [:attrs :value]) "")}))))

#?(:clj
   (defn- match-select-option [selects pred]
     (some (fn [{:keys [name options]}]
             (when-let [o (some #(when (pred %) %) options)]
               [name (:value o)]))
           selects)))

#?(:clj
   (defn- resolve-room-pair [selects input-els k room-num]
     (let [re (re-pattern (str "\\b" room-num "\\b"))
           hit (match-select-option selects #(or (re-find re (:value %)) (re-find re (:text %))))]
       (or hit
           (when-let [inp (some #(when (re-matches #"(?i)(dressing[-_]?room|resource|room)" (:name %)) %) input-els)]
             [(:name inp) (if (re-find #"\d+" (:value inp)) (str/replace (:value inp) #"\d+" room-num) room-num)])
           [k room-num]))))

#?(:clj
   (defn- resolve-plain-pair [selects input-names k v]
     (let [vl (str/lower-case v)
           hit (match-select-option selects #(or (= vl (str/lower-case (:value %)))
                                                 (= vl (str/lower-case (:text %)))))]
       (or hit [(or (some #(when (= (str/lower-case %) (str/lower-case k)) %) input-names)
                    (first input-names) k) v]))))

#?(:clj
   (defn- parse-form-pairs [req-body]
     (->> (str/split (str req-body) #"&")
          (remove str/blank?)
          (map (fn [pair]
                 (let [[k v] (str/split pair #"=" 2)]
                   [(plat/url-decode (or k "")) (plat/url-decode (or v ""))]))))))

#?(:clj
   (defn- resolve-booking-form-clj [html req-body]
     (let [dom (hickory/as-hickory (hickory/parse (str html)))
           form (select-primary-form (hsel/select (hsel/tag :form) dom))
           scope (or form dom)
           selects (extract-selects scope)
           input-els (extract-inputs scope)
           input-names (mapv :name input-els)
           out-pairs (mapv (fn [[k v]]
                             (if-let [[_ room-num] (re-matches #"^@room:(\d+)$" v)]
                               (resolve-room-pair selects input-els k room-num)
                               (resolve-plain-pair selects input-names k v)))
                           (parse-form-pairs req-body))]
       {:path (or (get-in form [:attrs :action]) "/bookings")
        :body (str/join "&" (map (fn [[k v]] (str (plat/url-encode k) "=" (plat/url-encode v))) out-pairs))})))

#?(:clj
   (defn- wait-for-home-clj [base]
     (loop [i 0]
       (if (>= i 25)
         (throw (ex-info "candidate server did not answer on / within timeout" {}))
         (let [r (try (http/get (str base "/") {:throw false :connect-timeout 1000 :timeout 2000})
                      (catch Exception _ nil))]
           (if (and r (>= (:status r) 200) (< (:status r) 300))
             (:body r)
             (do (plat/sleep-ms 250) (recur (inc i)))))))))

#?(:clj
   (defn- run-blind-http-probe-clj [runtime-dir req-path req-body]
     (let [port (with-open [s (ServerSocket. 0)] (.getLocalPort s))
           base (str "http://127.0.0.1:" port)
           srv (p/process [(plat/path runtime-dir "start.sh") (str port)]
                          {:dir runtime-dir
                           :extra-env {"LOYLY_DATA_FILE" (plat/path runtime-dir "probe-data.json")}
                           :out :string :err :string})]
       (try
         (let [home (wait-for-home-clj base)
               {:keys [path body ctype]}
               (if (= "@booking-form" req-path)
                 (assoc (resolve-booking-form-clj home req-body) :ctype "application/x-www-form-urlencoded")
                 {:path req-path :body req-body
                  :ctype (if (str/starts-with? (str/trim (str req-body)) "{")
                           "application/json" "application/x-www-form-urlencoded")})
               res (http/post (str base path) {:headers {"content-type" ctype} :body body :throw false :timeout 5000})]
           {"path" path "body" body "http_status" (:status res) "response_text" (str (:body res))})
         (finally (try (p/destroy srv) (catch Exception _ nil)))))))

#?(:cljs
   (defn- run-blind-http-probe-cljs [runtime-dir req-path req-body]
     (let [cwd (plat/cwd)
           clj-dir (first (filter #(plat/regular-file? (plat/path % "node_modules" "nbb" "cli.js"))
                                  [(plat/path cwd "harness" "loyly-clj") cwd (plat/path cwd "..") "/loyly-clj"]))
           _ (when-not clj-dir
               (throw (ex-info "could not locate harness/loyly-clj for nbb blind-probe" {:cwd cwd})))
           res (plat/exec-sync ["node" (plat/path clj-dir "node_modules" "nbb" "cli.js")
                                "-cp" (plat/path clj-dir "src")
                                "-m" "loyly.probes.pre-build" "blind-probe"
                                runtime-dir req-path req-body]
                               {:dir clj-dir})]
       (when-not (zero? (:exit res))
         (throw (ex-info (str "blind HTTP probe failed: " (str/trim (str (:err res) " " (:out res))))
                         {:exit (:exit res)})))
       (hjson/read-json (str/trim (:out res))))))

(defn default-probe-fn
  [{:keys [packet packet-sha256 review-sha256 grading-room request out]}]
  (let [runtime-dir (plat/path (plat/temp-dir) (str "loyly-blind-probe-" (plat/random-uuid-str)))
        req-path (get request "path" (:path request))
        req-body (get request "body" (:body request))]
    (plat/copy-tree (plat/path grading-room "impl") runtime-dir)
    (try
      (let [obs #?(:clj (run-blind-http-probe-clj runtime-dir req-path req-body)
                   :cljs (run-blind-http-probe-cljs runtime-dir req-path req-body))
            status (get obs "http_status")
            resp-file (plat/path out "response.txt")
            _ (plat/create-dirs out)
            _ (hjson/spit-utf8 resp-file (str (get obs "response_text") ""))
            verification (array-map
                          "schema" loyly/BLIND_PROBE
                          "item" loyly/BLIND_ITEM_ID
                          "candidate_sha256" (get packet "candidate_sha256")
                          "packet_sha256" packet-sha256
                          "review_sha256" review-sha256
                          "request" (array-map "method" "POST" "path" (get obs "path")
                                               "body" (get obs "body") "matches_answer" true)
                          "http_status" status
                          "accepted" (and (integer? status) (>= status 200) (< status 300))
                          "response_sha256" (d/file-sha256 resp-file))]
        (hjson/spit-utf8 (plat/path out "verification.json")
                         (str (hjson/compact-json verification) "\n"))
        verification)
      (finally
        (try (plat/delete-tree runtime-dir)
             (catch #?(:clj Exception :cljs :default) _ nil))))))
