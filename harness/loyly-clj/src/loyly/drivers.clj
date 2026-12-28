(ns loyly.drivers
  "Minimal Core cycle CLI: contract pin checking and clean-room grading-room verification.
   Optional runners, sandboxes, OCI, and Allure live in standalone plugins under plugins/."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.drivers.cli-util :as u]
            [loyly.grading-room :as gr]
            [loyly.hjson :as hjson]
            [loyly.live-contract :as live]))

(def GRADING-ROOM-ACTIONS ["prepare" "verify"])

(defn- resolve-repo [root]
  (let [root (str (fs/absolutize (or root ".")))]
    (cond
      (and (fs/directory? (fs/path root "harness" "schemas"))
           (fs/regular-file? (fs/path root "harness" "modules.sh"))) root
      (and (fs/directory? (fs/path root ".." ".." "harness" "schemas"))
           (fs/regular-file? (fs/path root ".." ".." "harness" "modules.sh")))
      (str (fs/absolutize (fs/path root ".." "..")))
      :else (u/die! (str "not a Löyly repo root (missing harness/schemas): " root)))))

(defn- prepare-grading-room! [repo [cand-room checklist-file out-dir source-room]]
  (when-not (and cand-room checklist-file out-dir)
    (u/die! "usage: loyly-clj grading-room prepare <candidate-room> <checklist.json> <out-dir> [<source-room>]"))
  (let [cand-abs (str (fs/absolutize cand-room))
        cl-abs (str (fs/absolutize checklist-file))
        schema-abs (str (fs/path repo "harness" "schemas" "allure-lifecycle-result.schema.json"))]
    (u/emit-json! (gr/prepare-grading-room
                   {:source-room (str (fs/absolutize (or source-room cand-room)))
                    :candidate-room cand-abs :checklist-file cl-abs :schema-file schema-abs
                    :out (str (fs/absolutize out-dir))
                    :candidate-sha256 (gr/candidate-digest cand-abs)
                    :checklist-sha256 (d/file-sha256 cl-abs)
                    :schema-sha256 (d/file-sha256 schema-abs)}))))

(defn- verify-grading-room! [[room-dir]]
  (when-not room-dir (u/die! "usage: loyly-clj grading-room verify <grading-room>"))
  (let [room-abs (str (fs/absolutize room-dir))
        rcpt (hjson/read-json (slurp (str (fs/path room-abs ".grading-room.json")) :encoding "UTF-8"))]
    (u/emit-json! (gr/verify-grading-room
                   {:out room-abs
                    :candidate-sha256 (get rcpt "candidateSha256")
                    :checklist-sha256 (get rcpt "checklistSha256")
                    :schema-sha256 (get rcpt "schemaSha256")
                    :project (or (get rcpt "project") "generic")
                    :blind-review (if (contains? rcpt "blindReview") (get rcpt "blindReview") false)}))))

(defn- invoke-grading-room! [{:keys [repo action args]}]
  (u/with-cli-errors
    #(case action
       "prepare" (prepare-grading-room! repo args)
       "verify" (verify-grading-room! args)
       (u/die! (str "grading-room actions: " (str/join "|" GRADING-ROOM-ACTIONS))))))

(defn- invoke-check-live! [{:keys [repo action args]}]
  (let [contract (if (= "--check" action) (first args) action)]
    (when-not contract (u/die! "usage: loyly-clj check-live <live-run.json>"))
    (u/with-cli-errors
      #(do (live/check-live-run (u/read-json-file contract (str "missing live-run contract: " contract))
                                :root repo
                                :schemas-dir (str (fs/path repo "harness" "schemas"))
                                :instructions-dir (str (fs/path repo "harness" "instructions")))
           (println "pinned cycle contract verified")
           0))))

(def ^:private DRIVER-DISPATCH
  {:check-live invoke-check-live!
   :pi invoke-check-live!
   :grading-room invoke-grading-room!})

(defn invoke!
  "Dispatch Core CLI commands (check-live, grading-room). Returns process exit code."
  [{:keys [driver action args root]}]
  (let [repo (resolve-repo root)]
    (if-let [handler (get DRIVER-DISPATCH (keyword driver))]
      (handler {:repo repo :action action :args args})
      (u/die! (str "unknown core driver: " driver " (expected check-live|grading-room)")))))

(defn- split-root-step [xs state]
  (let [a (first xs)]
    (cond
      (= a "--root") [(nnext xs) (assoc state :root (second xs))]
      (and (empty? (:args state)) (#{"-h" "--help" "help"} a)) [(next xs) (assoc state :help true)]
      :else [(next xs) (update state :args conj a)])))

(defn- split-root-opts [argv]
  (loop [xs (vec argv) state {:args [] :root nil :help false}]
    (if (seq xs)
      (let [[xs' state'] (split-root-step xs state)]
        (recur xs' state'))
      state)))

(defn -main [& argv]
  (let [{:keys [args root help]} (split-root-opts argv)]
    (if (or help (empty? args))
      (do (binding [*out* *err*]
            (println "usage: loyly-clj check-live <live-run.json> | grading-room prepare|verify <args...> [--root <repo>]"))
          (System/exit (if help 0 2)))
      (System/exit (or (invoke! {:driver (first args) :action (second args) :args (vec (drop 2 args)) :root root}) 1)))))
