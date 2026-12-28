(ns loyly.contracts
  "Core schema identifiers and contract path resolution under harness/schemas/
   and harness/instructions/ — zero dependency on harness/pi-durable/ or any
   project-specific namespace."
  (:require [loyly.platform :as plat]))

(def GRADING_ROOM "loyly.grading-room.v1")
(def BLIND_PACKET "loyly.blind-review-packet.v1")
(def BLIND_RESPONSE "loyly.blind-review-response.v1")
(def BLIND_PROBE "loyly.blind-review-probe.v1")
(def LEGACY_PANEL_PLAN "loyly.grading-panel-plan.v1")
(def PANEL_VM_RUN "loyly.panel-vm-run.v1")
(def PANEL_SUMMARY "loyly.grading-panel-summary.v1")
(def PANEL_REPORT "loyly.grading-panel-report.v1")

(def ITEM_ID_RE #"^\d\d-\d\d\d$")

(defn repo-schemas-dir
  "Return the core JSON schemas directory for a repo root."
  [repo]
  (str (plat/path repo "harness" "schemas")))

(defn repo-instructions-dir
  "Return the core agent instructions and panel plans directory for a repo root."
  [repo]
  (str (plat/path repo "harness" "instructions")))

(defn resolve-contract-file
  "Locate a contract file across preferred directories (first existing wins, else first candidate)."
  [filename dirs]
  (let [candidates (for [d dirs :when (some? d)] (str (plat/path d filename)))]
    (or (first (filter plat/regular-file? candidates))
        (first candidates))))

(defn schema-file
  "Resolve a JSON schema file from explicit :schemas-dir, :repo, or fallback dir."
  [filename {:keys [repo schemas-dir pi-durable]}]
  (resolve-contract-file
   filename
   [schemas-dir
    (when repo (repo-schemas-dir repo))
    pi-durable
    "harness/schemas"]))

(defn instruction-file
  "Resolve an instruction or panel-plan file from explicit :instructions-dir, :repo, or fallback dir."
  [filename {:keys [repo instructions-dir pi-durable]}]
  (resolve-contract-file
   filename
   [instructions-dir
    (when repo (repo-instructions-dir repo))
    pi-durable
    "harness/instructions"]))
