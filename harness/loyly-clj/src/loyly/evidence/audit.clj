(ns loyly.evidence.audit
  "Pure independent evidence auditor for graded cycle artifacts (.cljc).

   Inspects filed verdicts, surprises, blind-review outcomes, and optional
   Code Health receipts without ever mutating filed agent verdicts."
  (:require [clojure.string :as str]
            [loyly.evidence.validate-verdicts :as vv]))

(def SCHEMA "loyly.evidence-audit.v1")
(def DEFAULT-MIN-EVIDENCE-CHARS 16)

(def ^:private cycle-re #"^[0-9]{2}$")
(def ^:private sha256-re #"^[0-9a-f]{64}$")
(def ^:private stub-evidence-tokens #{"ok" "pass" "passed" "yes" "done" "todo" "tbd" "n/a" "none"})

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- finding [code item message]
  (array-map "code" code "item" item "message" message))

(defn- stub-evidence? [evidence min-chars]
  (let [trimmed (str/trim (str evidence))
        lowered (str/lower-case trimmed)]
    (or (< (count trimmed) min-chars)
        (contains? stub-evidence-tokens lowered))))

(defn- audit-verdict-entry [v min-chars]
  (let [item (get v "id")
        verdict (get v "verdict")
        evidence (get v "evidence")]
    (cond
      (= "fail" verdict)
      {:advisory [(finding "failed-item" item (str "filed fail verdict: " (str/trim evidence)))]}

      (stub-evidence? evidence min-chars)
      {:blocking [(finding "stub-evidence" item
                           (str "pass verdict lacks substantive evidence (" (count (str/trim evidence)) " chars)"))]}

      :else {})))

(defn- surprise-waived? [s]
  (or (= "resolved" (get s "status"))
      (and (true? (get s "waived"))
           (string? (get s "rationale"))
           (not (str/blank? (get s "rationale"))))))

(defn- audit-surprise-entry [s]
  (let [item (get s "item")
        obs (str/trim (str (get s "observation")))]
    (if (surprise-waived? s)
      {:advisory [(finding "waived-surprise" item (str "resolved/waived surprise: " obs))]}
      {:blocking [(finding "unresolved-surprise" item (str "unresolved surprise: " obs))]})))

(defn- blind-unusable? [entry]
  (or (false? (get entry "usable"))
      (contains? #{"unusable" "failed" "fail"} (str/lower-case (str (or (get entry "status") ""))))))

(defn- audit-blind-entry [entry]
  (check! (and (map? entry) (string? (get entry "item")) (not (str/blank? (get entry "item"))))
          "blind-review entry requires non-blank item" {:entry entry})
  (when (blind-unusable? entry)
    {:blocking [(finding "blind-unusable" (get entry "item")
                         (str "blind refusal review unusable: " (or (get entry "reason") "failed blind check")))]}))

(defn- validate-code-health-data [receipt]
  (check! (and (map? receipt) (= "loyly.code-health.v1" (get receipt "schema")))
          "code-health receipt must have schema loyly.code-health.v1" {:receipt receipt})
  (let [floor (get receipt "min_score")
        files (get receipt "files")]
    (check! (and (number? floor) (vector? files))
            "code-health receipt requires numeric min_score and files vector")
    (let [below (or (get receipt "below_floor")
                    (filterv #(< (double (get % "score" 0)) (double floor)) files))]
      (assoc receipt "below_floor" below))))

(defn- audit-code-health [receipt]
  (when receipt
    (let [validated (validate-code-health-data receipt)]
      {:blocking (mapv (fn [entry]
                         (finding "code-health-below-floor" (get entry "path")
                                  (str "Code Health " (get entry "score")
                                       " below floor " (get validated "min_score"))))
                       (get validated "below_floor"))})))

(defn- collect-findings [chunks]
  {:blocking (vec (mapcat :blocking chunks))
   :advisory (vec (mapcat :advisory chunks))})

(defn audit-cycle-evidence
  "Audit verdicts, surprises, optional blind-results, and optional code-health receipt.
   Returns a loyly.evidence-audit.v1 receipt with original_score_unchanged true."
  [{:keys [cycle checklist verdicts surprises blind-results code-health candidate-sha256 min-evidence-chars]
    :or {surprises [] blind-results [] min-evidence-chars DEFAULT-MIN-EVIDENCE-CHARS}}]
  (check! (and (string? cycle) (some? (re-matches cycle-re cycle)))
          "audit cycle must be two digits" {:cycle cycle})
  (when candidate-sha256
    (check! (and (string? candidate-sha256) (some? (re-matches sha256-re candidate-sha256)))
            "audit candidate_sha256 must be 64 hex" {:candidate-sha256 candidate-sha256}))
  (let [validated (vv/validate-verdict-data checklist verdicts surprises)
        chunks (concat (map #(audit-verdict-entry % min-evidence-chars) (:verdicts validated))
                       (map audit-surprise-entry (:surprises validated))
                       (keep audit-blind-entry blind-results)
                       (when code-health [(audit-code-health code-health)]))
        {:keys [blocking advisory]} (collect-findings chunks)
        total (count (:verdicts validated))
        outcome (if (empty? blocking) "ACCEPTABLE" "NEEDS_WORK")]
    (cond-> (array-map
             "schema" SCHEMA
             "cycle" cycle
             "outcome" outcome
             "original_score_unchanged" true
             "filed_score" (str (:pass validated) "/" total)
             "items_audited" total
             "blocking_findings" blocking
             "advisory_findings" advisory)
      candidate-sha256 (assoc "candidate_sha256" candidate-sha256))))

(defn validate-audit-receipt
  "Validate a loyly.evidence-audit.v1 receipt map and return it."
  [receipt]
  (check! (map? receipt) "evidence audit receipt must be a map")
  (check! (= SCHEMA (get receipt "schema")) "invalid evidence audit schema" {:schema (get receipt "schema")})
  (check! (true? (get receipt "original_score_unchanged")) "evidence audit must preserve original_score_unchanged true")
  (check! (contains? #{"ACCEPTABLE" "NEEDS_WORK"} (get receipt "outcome")) "invalid evidence audit outcome")
  (let [blocking (get receipt "blocking_findings")
        expected (if (empty? blocking) "ACCEPTABLE" "NEEDS_WORK")]
    (check! (= expected (get receipt "outcome"))
            "evidence audit outcome disagrees with blocking_findings"))
  receipt)

(defn- format-findings-section [title entries]
  (if (empty? entries)
    (str "## " title "\n\nNone.\n")
    (str "## " title "\n\n"
         (str/join "\n" (map #(str "- **`" (get % "item") "`** (`" (get % "code") "`): " (get % "message"))
                             entries))
         "\n")))

(defn render-audit-markdown
  "Render a human-readable Markdown report for a loyly.evidence-audit.v1 receipt."
  [receipt]
  (validate-audit-receipt receipt)
  (str "# Independent Evidence Audit — Cycle " (get receipt "cycle") "\n\n"
       "- **Outcome:** `" (get receipt "outcome") "`\n"
       "- **Filed score (unchanged):** `" (get receipt "filed_score") "`\n"
       "- **Items audited:** " (get receipt "items_audited") "\n"
       (when-let [sha (get receipt "candidate_sha256")]
         (str "- **Candidate SHA-256:** `" sha "`\n"))
       "\n"
       (format-findings-section "Blocking Findings" (get receipt "blocking_findings"))
       "\n"
       (format-findings-section "Advisory Findings" (get receipt "advisory_findings"))))
