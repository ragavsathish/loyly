(ns loyly.project.loyly.blind-probe
  "Port of harness/pi-durable/project/loyly/blind-probe.ts (.cljc).
  Uses real DOM parsers: org.clj-commons/hickory (:clj) and node-html-parser (:cljs)."
  (:require [clojure.string :as str]
            [loyly.platform :as plat]
            #?@(:clj [[hickory.core :as hickory]
                      [hickory.select :as hsel]]
                :cljs [["node-html-parser" :as html-parser]])))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

#?(:clj
   (defn- node-text [node]
     (cond
       (string? node) node
       (map? node) (apply str (map node-text (:content node)))
       :else "")))

(defn- parse-forms
  "Parse HTML DOM and return seq of {:method :action :field-names} for each <form>."
  [html]
  #?(:clj (let [dom (hickory/as-hickory (hickory/parse (str html)))]
            (for [form (hsel/select (hsel/tag :form) dom)
                  :let [attrs (:attrs form)
                        fields (concat (hsel/select (hsel/tag :input) form)
                                       (hsel/select (hsel/tag :select) form))]]
              {:method (some-> (:method attrs) str/lower-case)
               :action (:action attrs)
               :field-names (set (keep (comp :name :attrs) fields))}))
     :cljs (let [dom (.parse html-parser (str html))]
             (for [form (array-seq (.querySelectorAll dom "form"))
                   :let [fields (array-seq (.querySelectorAll form "input, select"))]]
               {:method (some-> (.getAttribute form "method") str/lower-case)
                :action (.getAttribute form "action")
                :field-names (set (keep #(.getAttribute % "name") fields))}))))

(defn- option-entry [v label]
  (when (and (string? v) (not (str/blank? v)))
    {:value v :label (str/trim label)}))

(defn- resource-select-options
  "Return vector of {:value :label} for the <select name='resource'> element, or nil."
  [html]
  #?(:clj (let [dom (hickory/as-hickory (hickory/parse (str html)))
                select (first (hsel/select (hsel/and (hsel/tag :select)
                                                     (hsel/attr :name #(= "resource" %)))
                                           dom))]
            (when select
              (vec (keep #(option-entry (get-in % [:attrs :value]) (node-text %))
                         (hsel/select (hsel/tag :option) select)))))
     :cljs (let [dom (.parse html-parser (str html))
                 select (.querySelector dom "select[name=\"resource\"]")]
             (when select
               (vec (keep #(option-entry (.getAttribute % "value") (.-text %))
                          (array-seq (.querySelectorAll select "option"))))))))

(defn- same-origin-path? [path]
  (and (boolean (re-matches #"/[A-Za-z0-9/?=&%._-]*" (str path)))
       (not (str/starts-with? (str path) "//"))))

(defn booking-form-action
  "Return the same-origin POST action path for the public booking form, or nil."
  [html]
  (let [required #{"household" "resource" "weekday" "start"}
        forms (filter #(and (= "post" (:method %)) (every? (:field-names %) required))
                      (parse-forms html))]
    (check! (<= (count forms) 1) "expected at most one public booking form")
    (when-let [form (first forms)]
      (let [path (:action form)]
        (check! (same-origin-path? path) "booking form action must be a same-origin path")
        path))))

(defn- form-encode [params]
  (->> params
       (map (fn [[k v]] (str (plat/url-encode (str k)) "=" (plat/url-encode (str v)))))
       (str/join "&")
       (#(str/replace % "+" "%20"))))

(defn- parse-form-body [body]
  (->> (str/split body #"&")
       (remove str/blank?)
       (map (fn [pair]
              (let [[k v] (str/split pair #"=" 2)]
                [(plat/url-decode (or k "")) (plat/url-decode (or v ""))])))
       (into {})))

(defn- assert-room-answer [params answer]
  (let [resource (get params "resource")
        room (some-> (when (string? resource) (re-matches #"^@room:(\d+)$" resource)) second)]
    (check! (and room (re-find (plat/re-flags "i" (str "^REQUEST:\\s*pukuhuone\\s+" room "\\s*\\|")) answer))
            "blind answer and requested room differ")
    room))

(defn resolve-room-in-public-form
  "Replace @room:N resource token with the matching public form option value."
  [html body answer]
  (let [params (parse-form-body body)
        token (re-matches #"^@room:(\d+)$" (str (get params "resource")))]
    (if-not token
      body
      (let [room (assert-room-answer params answer)
            options (resource-select-options html)
            _ (check! options "public booking form has no resource selection")
            matching (filter #(= (str/lower-case (:label %)) (str "pukuhuone " room)) options)]
        (check! (= 1 (count matching)) "blind room is not a unique public form option")
        (form-encode (assoc params "resource" (:value (first matching))))))))

(defn- named-resource [resources room]
  (filterv #(= (str/trim (str/lower-case (or (get % "name") ""))) (str "pukuhuone " room))
           resources))

(defn- booking-payload-from-match [{:keys [house resource role path modern-roles params]}]
  (let [payload (cond-> {"house" house
                         "household" (get params "household")
                         "resource" resource
                         "weekday" (get params "weekday")
                         "start" (get params "start")
                         "kind" "standing"}
                  modern-roles (assoc "bookerRole" role "actorRole" role)
                  (not modern-roles) (assoc "role" role))]
    (check! (every? #(and (string? %) (not (str/blank? %))) (vals payload))
            "public booking request is incomplete")
    {:path path :body (plat/compact-json payload) :content-type "application/json"}))

(defn- safe-house-id? [id]
  (boolean (and (string? id) (re-matches #"[A-Za-z0-9_-]+" id))))

(defn- extract-houses [house-listing]
  (cond
    (vector? house-listing) house-listing
    (and (map? house-listing) (vector? (get house-listing "houses"))) (get house-listing "houses")
    :else (throw (ex-info "public house API has no houses" {}))))

(defn- match-house-entry [house-scoped? room params house]
  (let [id (get house "id")
        policy (get house "policy")
        route (or (get policy "route") (get policy "bookingMode"))
        modern? (string? (get policy "bookingMode"))
        named (named-resource (get policy "resources") room)]
    (when (and (safe-house-id? id) (= route "self-service") (= 1 (count named)))
      {:house id
       :resource (get (first named) "id")
       :role (or (first (get policy "eligibleRoles")) (first (get policy "bookerRoles")))
       :path (if (or house-scoped? modern?) (str "/api/houses/" id "/bookings") "/api/bookings")
       :modern-roles modern?
       :params params})))

(defn- unique-booking-payload [matches]
  (check! (= 1 (count matches)) "blind room is not unique in the public self-service API")
  (booking-payload-from-match (first matches)))

(defn match-public-json-booking
  "Pure match of house listing data to a JSON booking request (no HTTP)."
  [house-listing body answer]
  (let [params (parse-form-body body)
        room (assert-room-answer params answer)
        houses (extract-houses house-listing)
        matches (vec (keep #(match-house-entry (vector? house-listing) room params %) houses))]
    (unique-booking-payload matches)))

(defn- fetch-house-state-match [{:keys [base fetch-fn room params]} house]
  (let [id (get house "id")]
    (when (safe-house-id? id)
      (let [state (fetch-fn {:method "GET" :url (str base "/api/houses/" id "/state") :timeout-ms 1000})]
        (when (:ok state)
          (let [parsed (plat/parse-json-native (:body state))
                policy (get parsed "policy")
                named (named-resource (get parsed "resources") room)]
            (when (and (= (get-in parsed ["route" "kind"]) "self-service") (= 1 (count named)))
              {:house id
               :resource (get (first named) "id")
               :role (or (first (get policy "eligibleRoles")) (first (get policy "bookerRoles")))
               :path (str "/api/houses/" id "/bookings")
               :modern-roles (string? (get policy "bookingMode"))
               :params params})))))))

(defn public-json-booking
  "Resolve booking via GET `:fetch-fn` taking `{:method :url :timeout-ms}`."
  [base body answer & {:keys [fetch-fn]}]
  (check! fetch-fn "public-json-booking needs :fetch-fn")
  (let [res (fetch-fn {:method "GET" :url (str base "/api/houses") :timeout-ms 1000})
        _ (check! (:ok res) "no public booking form or house API" res)
        listing (plat/parse-json-native (:body res))]
    (try
      (match-public-json-booking listing body answer)
      (catch #?(:clj Exception :cljs :default) _
        (let [params (parse-form-body body)
              room (assert-room-answer params answer)
              houses (if (vector? listing) listing (get listing "houses"))
              ctx {:base base :fetch-fn fetch-fn :room room :params params}]
          (unique-booking-payload (vec (keep #(fetch-house-state-match ctx %) houses))))))))