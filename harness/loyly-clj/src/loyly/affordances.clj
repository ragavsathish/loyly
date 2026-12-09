(ns loyly.affordances
  "Framework-agnostic UX affordance contract loader, validator, and action-call
   resolver (.clj).

   Implements the three-layer affordance model:
     1. Contract  (affordances.yaml) — actions, screens, must/seen, WebMCP tools,
                                       conformance rules, and step vocabulary
     2. Theme     (tokens.json)      — Design Tokens Format Module 2025.10 (DTCG)
     3. Binding   (bindings/*.yaml)  — design-system CSS selectors for abstract
                                       Open UI / ARIA components"
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clj-yaml.core :as yaml]
            [clojure.string :as str]))

(defn- parse-yaml-file [path]
  (when-not (fs/regular-file? path)
    (throw (ex-info (str "missing YAML file: " path) {:path (str path)})))
  (yaml/parse-string (slurp (str path)) :keywords false))

(defn- merge-contracts [base child]
  (-> (merge base child)
      (assoc "audience" (merge (get base "audience") (get child "audience"))
             "actions" (merge (get base "actions") (get child "actions"))
             "types" (merge (get base "types") (get child "types"))
             "screens" (merge (get base "screens") (get child "screens"))
             "ui" (merge (get base "ui") (get child "ui"))
             "conformance" (vec (distinct (concat (get base "conformance")
                                                  (get child "conformance"))))
             "steps" (merge (get base "steps") (get child "steps")))))

(defn load-contract
  "Load an affordances.yaml contract, recursively composing any `extends:` parent."
  ([path] (load-contract path #{}))
  ([path seen]
   (let [abs (str (fs/canonicalize path))]
     (when (contains? seen abs)
       (throw (ex-info (str "cyclic extends in affordances contract: " abs) {:path abs})))
     (let [doc (parse-yaml-file abs)
           ext (get doc "extends")]
       (if (and (string? ext) (not (str/blank? ext)))
         (let [parent-path (str (fs/path (fs/parent abs) ext))
               parent (load-contract parent-path (conj seen abs))]
           (-> (merge-contracts parent (dissoc doc "extends"))
               (assoc "_source" abs "_parent" parent-path)))
         (assoc doc "_source" abs))))))

(defn- screen-neighbors [screens cur]
  (let [linked (vals (get-in screens [cur "links"]))
        reached-from (for [[sid sc] screens :when (= cur (get sc "reachedFrom"))] sid)]
    (filter #(contains? screens %) (concat linked reached-from))))

(defn- bfs-screens [screens root-id]
  (loop [queue [root-id] visited #{}]
    (let [cur (first queue)]
      (cond
        (nil? cur) visited
        (contains? visited cur) (recur (subvec queue 1) visited)
        :else (recur (into (subvec queue 1) (screen-neighbors screens cur))
                     (conj visited cur))))))

(defn- reachable-screens [screens]
  (let [by-path (into {} (for [[id s] screens] [(get s "path") id]))]
    (if-let [root-id (get by-path "/")]
      (bfs-screens screens root-id)
      #{})))

(defn- abstract-components-used [contract]
  (let [ui (get contract "ui")
        ui-comps (vals (select-keys ui ["action" "submit" "outcome" "refusal" "link"]))
        input-comps (for [[_ action] (get contract "actions")
                          [_ spec] (get action "input")
                          :let [c (get spec "component")]
                          :when (string? c)]
                      c)]
    (set (remove str/blank? (concat ui-comps input-comps)))))

(defn- valid-color-token? [v]
  (and (map? v) (= "color" (get v "$type")) (map? (get v "$value"))))

(defn- validate-token-doc [doc]
  (let [schema (get doc "$schema")
        colors (get doc "color")
        color-errs (for [[k v] colors :when (not (valid-color-token? v))]
                     (str "color." k " must declare $type=\"color\" and object $value"))]
    (vec (concat
          (when-not (and (string? schema) (str/includes? schema "designtokens.org"))
            ["tokens.json must declare a DTCG $schema URL"])
          (when-not (and (map? colors) (seq colors))
            ["tokens.json must define a non-empty color group"])
          color-errs))))

(defn validate-tokens
  "Validate DTCG 2025.10 tokens.json structure; returns vector of error strings."
  [tokens-path]
  (if-not (fs/regular-file? tokens-path)
    [(str "missing tokens file: " tokens-path)]
    (validate-token-doc (json/parse-string (slurp (str tokens-path))))))

(defn- missing-selector-errors [rec needed]
  (for [comp-name (sort needed)
        :let [sel (get rec comp-name)]
        :when (or (not (string? sel)) (str/blank? sel))]
    (str "binding.yaml recognise missing selector for abstract component: " comp-name)))

(defn validate-binding
  "Validate a design-system binding.yaml against all abstract components in contract."
  [binding-path contract]
  (if-not (fs/regular-file? binding-path)
    [(str "missing binding file: " binding-path)]
    (let [b (parse-yaml-file binding-path)
          rec (get b "recognise")]
      (vec (concat
            (when (str/blank? (str (get b "system")))
              ["binding.yaml must declare a non-empty system name"])
            (when-not (map? rec)
              ["binding.yaml must declare a recognise selector map"])
            (missing-selector-errors rec (abstract-components-used contract)))))))

(defn- valid-http-call? [call]
  (and (map? call)
       (#{"GET" "POST" "PUT" "PATCH" "DELETE"} (get call "method"))
       (string? (get call "path"))
       (str/starts-with? (get call "path") "/")))

(defn- validate-action-rejections [aid rejections actions screens]
  (mapcat
   (fn [[rej-id rej]]
     (concat
      (for [off (get rej "offers") :when (not (contains? actions off))]
        (str "action " aid " rejection " rej-id " offers undeclared action: " off))
      (for [lnk (get rej "links") :when (not (contains? screens lnk))]
        (str "action " aid " rejection " rej-id " links undeclared screen: " lnk))))
   rejections))

(defn- validate-single-action [aid action {:keys [actions screens audience]}]
  (concat
   (when (str/blank? (str (get action "intent")))
     [(str "action " aid " missing intent")])
   (when (str/blank? (str (get-in action ["tool" "name"])))
     [(str "action " aid " missing tool.name")])
   (when-not (valid-http-call? (get action "call"))
     [(str "action " aid " has invalid call (needs HTTP method and /path)")])
   (for [role (get action "audience") :when (not (contains? audience role))]
     (str "action " aid " names undeclared audience: " role))
   (validate-action-rejections aid (get action "rejections") actions screens)))

(defn- duplicate-tool-errors [actions]
  (second
   (reduce
    (fn [[seen errs] [aid action]]
      (let [tname (get-in action ["tool" "name"])]
        (cond
          (str/blank? (str tname)) [seen errs]
          (contains? seen tname) [seen (conj errs (str "duplicate tool.name " tname " on " aid " and " (get seen tname)))]
          :else [(assoc seen tname aid) errs])))
    [{} []]
    actions)))

(defn- validate-actions [actions screens audience]
  (let [ctx {:actions actions :screens screens :audience audience}]
    (concat (duplicate-tool-errors actions)
            (mapcat (fn [[aid action]] (validate-single-action aid action ctx)) actions))))

(defn- screen-ref-errors [sid screen screens]
  (concat
   (when-let [rf (get screen "reachedFrom")]
     (when-not (contains? screens rf)
       [(str "screen " sid " reachedFrom undeclared screen: " rf)]))
   (for [[lbl target] (get screen "links") :when (not (contains? screens target))]
     (str "screen " sid " link " lbl " targets undeclared screen: " target))))

(defn- validate-single-screen [sid screen {:keys [actions screens reached]}]
  (concat
   (when-not (and (string? (get screen "path")) (str/starts-with? (get screen "path") "/"))
     [(str "screen " sid " missing valid /path")])
   (when-not (contains? reached sid)
     [(str "screen " sid " is not reachable from /")])
   (for [off (get screen "offers") :when (not (contains? actions off))]
     (str "screen " sid " offers undeclared action: " off))
   (screen-ref-errors sid screen screens)))

(defn- validate-screens [screens actions]
  (let [ctx {:actions actions :screens screens :reached (reachable-screens screens)}]
    (mapcat (fn [[sid screen]] (validate-single-screen sid screen ctx)) screens)))

(defn- resolve-tokens-path [contract tokens-path]
  (or tokens-path
      (when-let [t (get-in contract ["ui" "tokens"])]
        (when-let [src (get contract "_source")]
          (str (fs/path (fs/parent src) t))))))

(defn validate-contract
  "Validate a loaded affordances contract (plus optional tokens & binding paths).
   Returns {:ok bool :slice ... :counts ... :errors [...] :components [...]}."
  [contract & {:keys [tokens-path binding-path]}]
  (let [actions (get contract "actions")
        screens (get contract "screens")
        steps (get contract "steps")
        top-errs (for [k ["slice" "version" "actions" "screens" "ui" "conformance"]
                       :when (nil? (get contract k))]
                   (str "missing required top-level key: " k))
        step-errs (for [[phrase aid] steps :when (not (contains? actions aid))]
                    (str "step " (pr-str phrase) " maps to undeclared action: " aid))
        resolved-tokens (resolve-tokens-path contract tokens-path)
        errors (vec (concat top-errs
                            (validate-actions actions screens (set (keys (get contract "audience"))))
                            (validate-screens screens actions)
                            step-errs
                            (when resolved-tokens (validate-tokens resolved-tokens))
                            (when binding-path (validate-binding binding-path contract))))
        comps (sort (abstract-components-used contract))]
    {:ok (empty? errors)
     :slice (get contract "slice")
     :version (get contract "version")
     :counts {:actions (count actions) :screens (count screens)
              :conformance (count (get contract "conformance"))
              :steps (count steps) :components (count comps)}
     :components (vec comps)
     :tools (vec (sort (map #(get-in % ["tool" "name"]) (vals actions))))
     :errors errors}))

(defn- interpolate [template params]
  (str/replace (str template) #"\{([^}]+)\}"
               (fn [[_ k]]
                 (if (contains? params k)
                   (str (get params k))
                   (throw (ex-info (str "missing parameter for affordance call: " k)
                                   {:param k :available (keys params)}))))))

(defn- find-action [actions action-or-tool]
  (or (get actions action-or-tool)
      (some (fn [[_ a]] (when (= action-or-tool (get-in a ["tool" "name"])) a)) actions)
      (throw (ex-info (str "unknown affordance action/tool: " action-or-tool)
                      {:action action-or-tool}))))

(defn resolve-action-call
  "Resolve an affordance action's HTTP call (method, path, body) by action ID or
   WebMCP tool.name from a contract and parameter map."
  [contract action-or-tool params]
  (let [action (find-action (get contract "actions") action-or-tool)
        call (get action "call")
        body-tpl (get call "body")
        body (when (map? body-tpl)
               (into {} (for [[k v] body-tpl] [k (interpolate v params)])))]
    (cond-> {:method (get call "method")
             :path (interpolate (get call "path") params)
             :tool (get-in action ["tool" "name"])}
      body (assoc :body body))))

(def ^:private CLI-OPT-FLAGS
  {"--root" :root "--tokens" :tokens "--binding" :binding})

(defn- parse-arg-step [xs pos opts]
  (if-let [k (get CLI-OPT-FLAGS (first xs))]
    [(nnext xs) pos (assoc opts k (second xs))]
    [(next xs) (conj pos (first xs)) opts]))

(defn- parse-args [argv]
  (loop [xs (vec argv) pos [] opts {}]
    (if (seq xs)
      (let [[xs' pos' opts'] (parse-arg-step xs pos opts)]
        (recur xs' pos' opts'))
      {:pos pos :opts opts})))

(defn- resolve-cli-path [root p]
  (when p
    (if (or (fs/absolute? p) (fs/exists? p)) p (str (fs/path (or root ".") p)))))

(defn- require-target! [target usage]
  (when-not target
    (binding [*out* *err*] (println usage))
    (System/exit 2)))

(defn -main [& argv]
  (let [{:keys [pos opts]} (parse-args argv)
        [cmd raw-target] pos
        root (:root opts)
        target (resolve-cli-path root raw-target)]
    (case cmd
      "check"
      (do (require-target! target "usage: loyly-clj affordances check <affordances.yaml> [--tokens <tokens.json>] [--binding <binding.yaml>]")
          (let [res (validate-contract (load-contract target)
                                       :tokens-path (resolve-cli-path root (:tokens opts))
                                       :binding-path (resolve-cli-path root (:binding opts)))]
            (println (json/generate-string res {:pretty true}))
            (System/exit (if (:ok res) 0 1))))
      "show"
      (do (require-target! target "usage: loyly-clj affordances show <affordances.yaml>")
          (println (json/generate-string (dissoc (load-contract target) "_source" "_parent") {:pretty true}))
          (System/exit 0))
      (do (binding [*out* *err*]
            (println "usage: loyly-clj affordances <check|show> <affordances.yaml> [--tokens <tokens.json>] [--binding <binding.yaml>]"))
          (System/exit 2)))))
