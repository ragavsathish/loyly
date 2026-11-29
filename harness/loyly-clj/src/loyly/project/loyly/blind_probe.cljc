(ns loyly.project.loyly.blind-probe
  "Port of harness/pi-durable/project/loyly/blind-probe.ts (.cljc).
  Uses real DOM parsers: org.clj-commons/hickory (:clj) and node-html-parser (:cljs)."
  (:require [clojure.string :as str]
            [loyly.platform :as plat]
            #?@(:clj [[hickory.core :as hickory]
                      [hickory.select :as hsel]]
                :cljs [["node-html-parser" :as html-parser]])))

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

(defn- resource-select-options
  "Return vector of {:value :label} for the <select name='resource'> element, or nil."
  [html]
  #?(:clj (let [dom (hickory/as-hickory (hickory/parse (str html)))
                select (first (hsel/select (hsel/and (hsel/tag :select)
                                                     (hsel/attr :name #(= "resource" %)))
                                           dom))]
            (when select
              (vec (for [opt (hsel/select (hsel/tag :option) select)
                         :let [v (get-in opt [:attrs :value])]
                         :when (and (string? v) (not (str/blank? v)))]
                     {:value v :label (str/trim (node-text opt))}))))
     :cljs (let [dom (.parse html-parser (str html))
                 select (.querySelector dom "select[name=\"resource\"]")]
             (when select
               (vec (for [opt (array-seq (.querySelectorAll select "option"))
                          :let [v (.getAttribute opt "value")]
                          :when (and (string? v) (not (str/blank? v)))]
                      {:value v :label (str/trim (.-text opt))}))))))

(defn booking-form-action
  "Return the same-origin POST action path for the public booking form, or nil."
  [html]
  (let [required #{"household" "resource" "weekday" "start"}
        forms (filter (fn [{:keys [method field-names]}]
                        (and (= "post" method)
                             (every? field-names required)))
                      (parse-forms html))]
    (when (> (count forms) 1)
      (throw (ex-info "expected at most one public booking form" {})))
    (when (seq forms)
      (let [path (:action (first forms))]
        (when (or (not (re-matches #"/[A-Za-z0-9/?=&%._-]*" (str path)))
                  (str/starts-with? (str path) "//"))
          (throw (ex-info "booking form action must be a same-origin path" {})))
        path))))

(defn- form-encode [params]
  (->> params
       (map (fn [[k v]]
              (str (plat/url-encode (str k))
                   "="
                   (plat/url-encode (str v)))))
       (str/join "&")
       (#(str/replace % "+" "%20"))))

(defn- parse-form-body [body]
  (->> (str/split body #"&")
       (remove str/blank?)
       (map (fn [pair]
              (let [[k v] (str/split pair #"=" 2)]
                [(plat/url-decode (or k ""))
                 (plat/url-decode (or v ""))])))
       (into {})))

(defn resolve-room-in-public-form
  "Replace @room:N resource token with the matching public form option value."
  [html body answer]
  (let [params (parse-form-body body)
        token (re-matches #"^@room:(\d+)$" (str (get params "resource")))]
    (if-not token
      body
      (do
        (when-not (re-find (plat/re-flags "i" (str "^REQUEST:\\s*pukuhuone\\s+" (second token) "\\s*\\|"))
                           answer)
          (throw (ex-info "blind answer and requested room differ" {})))
        (let [options (resource-select-options html)]
          (when-not options
            (throw (ex-info "public booking form has no resource selection" {})))
          (let [matching (filter #(= (str/lower-case (:label %))
                                     (str "pukuhuone " (second token)))
                                 options)]
            (when-not (= 1 (count matching))
              (throw (ex-info "blind room is not a unique public form option" {})))
            (form-encode (assoc params "resource" (:value (first matching))))))))))

(defn- assert-room-answer [params answer]
  (let [resource (get params "resource")
        room (some-> (when (string? resource) (re-matches #"^@room:(\d+)$" resource))
                     second)]
    (when (or (nil? room)
              (not (re-find (plat/re-flags "i" (str "^REQUEST:\\s*pukuhuone\\s+" room "\\s*\\|"))
                            answer)))
      (throw (ex-info "blind answer and requested room differ" {})))
    room))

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
    (when-not (every? #(and (string? %) (not (str/blank? %))) (vals payload))
      (throw (ex-info "public booking request is incomplete" {})))
    {:path path :body (plat/compact-json payload) :content-type "application/json"}))

(defn match-public-json-booking
  "Pure match of house listing data to a JSON booking request (no HTTP)."
  [house-listing body answer]
  (let [params (parse-form-body body)
        room (assert-room-answer params answer)
        houses (cond
                 (vector? house-listing) house-listing
                 (and (map? house-listing) (vector? (get house-listing "houses")))
                 (get house-listing "houses")
                 :else (throw (ex-info "public house API has no houses" {})))
        house-scoped? (vector? house-listing)
        matches
        (vec
         (keep
          (fn [house]
            (let [id (get house "id")]
              (when (and (string? id) (re-matches #"[A-Za-z0-9_-]+" id))
                (let [policy (get house "policy")
                      resources (get policy "resources")
                      route (or (get policy "route") (get policy "bookingMode"))
                      modern? (string? (get policy "bookingMode"))
                      path (if (or house-scoped? modern?)
                             (str "/api/houses/" id "/bookings")
                             "/api/bookings")
                      named (named-resource resources room)]
                  (when (and (= route "self-service") (= 1 (count named)))
                    {:house id
                     :resource (get (first named) "id")
                     :role (or (first (get policy "eligibleRoles"))
                               (first (get policy "bookerRoles")))
                     :path path
                     :modern-roles modern?
                     :params params})))))
          houses))]
    (when-not (= 1 (count matches))
      (throw (ex-info "blind room is not unique in the public self-service API" {})))
    (booking-payload-from-match (first matches))))

(defn public-json-booking
  "Resolve booking via GET `:fetch-fn` taking `{:method :url :timeout-ms}`."
  [base body answer & {:keys [fetch-fn]}]
  (when-not fetch-fn
    (throw (ex-info "public-json-booking needs :fetch-fn" {})))
  (let [res (fetch-fn {:method "GET" :url (str base "/api/houses") :timeout-ms 1000})]
    (when-not (:ok res)
      (throw (ex-info "no public booking form or house API" res)))
    (let [listing (plat/parse-json-native (:body res))]
      (try
        (match-public-json-booking listing body answer)
        (catch #?(:clj Exception :cljs :default) _
          (let [params (parse-form-body body)
                room (assert-room-answer params answer)
                houses (if (vector? listing) listing (get listing "houses"))
                matches (atom [])]
            (doseq [house houses]
              (let [id (get house "id")]
                (when (and (string? id) (re-matches #"[A-Za-z0-9_-]+" id))
                  (let [state (fetch-fn {:method "GET"
                                         :url (str base "/api/houses/" id "/state")
                                         :timeout-ms 1000})]
                    (when (:ok state)
                      (let [parsed (plat/parse-json-native (:body state))
                            resources (get parsed "resources")
                            route (get-in parsed ["route" "kind"])
                            policy (get parsed "policy")
                            named (named-resource resources room)]
                        (when (and (= route "self-service") (= 1 (count named)))
                          (swap! matches conj
                                 {:house id
                                  :resource (get (first named) "id")
                                  :role (or (first (get policy "eligibleRoles"))
                                            (first (get policy "bookerRoles")))
                                  :path (str "/api/houses/" id "/bookings")
                                  :modern-roles (string? (get policy "bookingMode"))
                                  :params params})))))))
            (when-not (= 1 (count @matches))
              (throw (ex-info "blind room is not unique in the public self-service API" {})))
            (booking-payload-from-match (first @matches)))))))))