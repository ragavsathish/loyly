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
               (assoc "_source" abs
                      "_parent" parent-path)))
         (assoc doc "_source" abs))))))

(defn- reachable-screens [screens]
  (let [by-path (into {} (for [[id s] screens] [(get s "path") id]))
        root-id (get by-path "/")]
    (if-not root-id
      #{}
      (loop [queue [root-id]
             visited #{}]
        (if-let [cur (first queue)]
          (if (contains? visited cur)
            (recur (subvec queue 1) visited)
            (let [s (get screens cur)
                  linked (vals (get s "links"))
                  reached-from (for [[sid sc] screens
                                     :when (= cur (get sc "reachedFrom"))]
                                 sid)
                  next-ids (filter #(contains? screens %) (concat linked reached-from))]
              (recur (into (subvec queue 1) next-ids) (conj visited cur))))
          visited)))))

(defn- abstract-components-used [contract]
  (let [ui (get contract "ui")
        ui-comps (vals (select-keys ui ["action" "submit" "outcome" "refusal" "link"]))
        input-comps (for [[_ action] (get contract "actions")
                          [_ spec] (get action "input")
                          :let [c (get spec "component")]
                          :when (string? c)]
                      c)]
    (set (remove str/blank? (concat ui-comps input-comps)))))

(defn validate-tokens
  "Validate DTCG 2025.10 tokens.json structure; returns vector of error strings."
  [tokens-path]
  (if-not (fs/regular-file? tokens-path)
    [(str "missing tokens file: " tokens-path)]
    (let [doc (json/parse-string (slurp (str tokens-path)))
          colors (get doc "color")
          errs (transient [])]
      (when-not (and (string? (get doc "$schema"))
                     (str/includes? (get doc "$schema") "designtokens.org"))
        (conj! errs "tokens.json must declare a DTCG $schema URL"))
      (when-not (and (map? colors) (seq colors))
        (conj! errs "tokens.json must define a non-empty color group"))
      (doseq [[k v] colors]
        (when-not (and (map? v) (= "color" (get v "$type")) (map? (get v "$value")))
          (conj! errs (str "color." k " must declare $type=\"color\" and object $value"))))
      (persistent! errs))))

(defn validate-binding
  "Validate a design-system binding.yaml against all abstract components in contract."
  [binding-path contract]
  (if-not (fs/regular-file? binding-path)
    [(str "missing binding file: " binding-path)]
    (let [b (parse-yaml-file binding-path)
          rec (get b "recognise")
          needed (abstract-components-used contract)
          errs (transient [])]
      (when (str/blank? (str (get b "system")))
        (conj! errs "binding.yaml must declare a non-empty system name"))
      (when-not (map? rec)
        (conj! errs "binding.yaml must declare a recognise selector map"))
      (doseq [comp-name (sort needed)]
        (let [sel (get rec comp-name)]
          (when (or (not (string? sel)) (str/blank? sel))
            (conj! errs (str "binding.yaml recognise missing selector for abstract component: " comp-name)))))
      (persistent! errs))))

(defn validate-contract
  "Validate a loaded affordances contract (plus optional tokens & binding paths).
   Returns {:ok bool :slice ... :counts ... :errors [...] :components [...]}."
  [contract & {:keys [tokens-path binding-path]}]
  (let [actions (get contract "actions")
        screens (get contract "screens")
        audience (set (keys (get contract "audience")))
        ui (get contract "ui")
        steps (get contract "steps")
        errs (transient [])]
    (doseq [k ["slice" "version" "actions" "screens" "ui" "conformance"]]
      (when (nil? (get contract k))
        (conj! errs (str "missing required top-level key: " k))))
    (let [tool-names (atom {})]
      (doseq [[aid action] actions]
        (when (str/blank? (str (get action "intent")))
          (conj! errs (str "action " aid " missing intent")))
        (let [tname (get-in action ["tool" "name"])]
          (cond
            (str/blank? (str tname))
            (conj! errs (str "action " aid " missing tool.name"))
            (contains? @tool-names tname)
            (conj! errs (str "duplicate tool.name " tname " on " aid " and " (get @tool-names tname)))
            :else (swap! tool-names assoc tname aid)))
        (let [call (get action "call")]
          (when-not (and (map? call)
                         (#{"GET" "POST" "PUT" "PATCH" "DELETE"} (get call "method"))
                         (string? (get call "path"))
                         (str/starts-with? (get call "path") "/"))
            (conj! errs (str "action " aid " has invalid call (needs HTTP method and /path)"))))
        (doseq [role (get action "audience")]
          (when-not (contains? audience role)
            (conj! errs (str "action " aid " names undeclared audience: " role))))
        (doseq [[rej-id rej] (get action "rejections")]
          (doseq [off (get rej "offers")]
            (when-not (contains? actions off)
              (conj! errs (str "action " aid " rejection " rej-id " offers undeclared action: " off))))
          (doseq [lnk (get rej "links")]
            (when-not (contains? screens lnk)
              (conj! errs (str "action " aid " rejection " rej-id " links undeclared screen: " lnk)))))))
    (let [reached (reachable-screens screens)]
      (doseq [[sid screen] screens]
        (when-not (and (string? (get screen "path")) (str/starts-with? (get screen "path") "/"))
          (conj! errs (str "screen " sid " missing valid /path")))
        (when-not (contains? reached sid)
          (conj! errs (str "screen " sid " is not reachable from /")))
        (doseq [off (get screen "offers")]
          (when-not (contains? actions off)
            (conj! errs (str "screen " sid " offers undeclared action: " off))))
        (when-let [rf (get screen "reachedFrom")]
          (when-not (contains? screens rf)
            (conj! errs (str "screen " sid " reachedFrom undeclared screen: " rf))))
        (doseq [[lbl target] (get screen "links")]
          (when-not (contains? screens target)
            (conj! errs (str "screen " sid " link " lbl " targets undeclared screen: " target))))))
    (doseq [[phrase aid] steps]
      (when-not (contains? actions aid)
        (conj! errs (str "step " (pr-str phrase) " maps to undeclared action: " aid))))
    (let [resolved-tokens (or tokens-path
                              (when-let [t (get ui "tokens")]
                                (when-let [src (get contract "_source")]
                                  (str (fs/path (fs/parent src) t)))))
          token-errs (when resolved-tokens (validate-tokens resolved-tokens))
          binding-errs (when binding-path (validate-binding binding-path contract))
          errors (vec (concat (persistent! errs) token-errs binding-errs))
          comps (sort (abstract-components-used contract))]
      {:ok (empty? errors)
       :slice (get contract "slice")
       :version (get contract "version")
       :counts {:actions (count actions)
                :screens (count screens)
                :conformance (count (get contract "conformance"))
                :steps (count steps)
                :components (count comps)}
       :components (vec comps)
       :tools (vec (sort (map #(get-in % ["tool" "name"]) (vals actions))))
       :errors errors})))

(defn- interpolate [template params]
  (str/replace (str template) #"\{([^}]+)\}"
               (fn [[_ k]]
                 (if (contains? params k)
                   (str (get params k))
                   (throw (ex-info (str "missing parameter for affordance call: " k)
                                   {:param k :available (keys params)}))))))

(defn resolve-action-call
  "Resolve an affordance action's HTTP call (method, path, body) by action ID or
   WebMCP tool.name from a contract and parameter map."
  [contract action-or-tool params]
  (let [actions (get contract "actions")
        action (or (get actions action-or-tool)
                   (some (fn [[_ a]]
                           (when (= action-or-tool (get-in a ["tool" "name"])) a))
                         actions))]
    (when-not action
      (throw (ex-info (str "unknown affordance action/tool: " action-or-tool)
                      {:action action-or-tool})))
    (let [call (get action "call")
          path (interpolate (get call "path") params)
          body-tpl (get call "body")
          body (when (map? body-tpl)
                 (into {} (for [[k v] body-tpl]
                            [k (interpolate v params)])))]
      (cond-> {:method (get call "method")
               :path path
               :tool (get-in action ["tool" "name"])}
        body (assoc :body body)))))

(defn- parse-args [argv]
  (loop [xs (vec argv) pos [] opts {}]
    (if-let [a (first xs)]
      (case a
        "--root" (recur (nnext xs) pos (assoc opts :root (second xs)))
        "--tokens" (recur (nnext xs) pos (assoc opts :tokens (second xs)))
        "--binding" (recur (nnext xs) pos (assoc opts :binding (second xs)))
        (recur (next xs) (conj pos a) opts))
      {:pos pos :opts opts})))

(defn- resolve-cli-path [root p]
  (when p
    (if (or (fs/absolute? p) (fs/exists? p))
      p
      (str (fs/path (or root ".") p)))))

(defn -main [& argv]
  (let [{:keys [pos opts]} (parse-args argv)
        [cmd raw-target] pos
        root (:root opts)
        target (resolve-cli-path root raw-target)
        tokens (resolve-cli-path root (:tokens opts))
        binding (resolve-cli-path root (:binding opts))]
    (case cmd
      "check"
      (do
        (when-not target
          (binding [*out* *err*]
            (println "usage: loyly-clj affordances check <affordances.yaml> [--tokens <tokens.json>] [--binding <binding.yaml>]"))
          (System/exit 2))
        (let [contract (load-contract target)
              res (validate-contract contract
                                     :tokens-path tokens
                                     :binding-path binding)]
          (println (json/generate-string res {:pretty true}))
          (System/exit (if (:ok res) 0 1))))

      "show"
      (do
        (when-not target
          (binding [*out* *err*]
            (println "usage: loyly-clj affordances show <affordances.yaml>"))
          (System/exit 2))
        (let [contract (dissoc (load-contract target) "_source" "_parent")]
          (println (json/generate-string contract {:pretty true}))
          (System/exit 0)))

      (do
        (binding [*out* *err*]
          (println "usage: loyly-clj affordances <check|show> <affordances.yaml> [--tokens <tokens.json>] [--binding <binding.yaml>]"))
        (System/exit 2)))))
