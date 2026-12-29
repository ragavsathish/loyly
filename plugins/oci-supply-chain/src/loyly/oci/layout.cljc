(ns loyly.oci.layout
  "OCI 1.1 Image Layout primitives and provenance referrer write/verify (.cljc)."
  (:require [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.hjson :as hjson]
            [loyly.oci.secrets :as sec]
            [loyly.platform :as plat]))

(def PROVENANCE-SCHEMA "loyly.cycle-provenance.v1")
(def OCI-IMAGE-MANIFEST-MEDIA-TYPE "application/vnd.oci.image.manifest.v1+json")
(def OCI-IMAGE-INDEX-MEDIA-TYPE "application/vnd.oci.image.index.v1+json")
(def OCI-EMPTY-CONFIG-MEDIA-TYPE "application/vnd.oci.empty.v1+json")
(def OCI-PROVENANCE-ARTIFACT-TYPE "application/vnd.loyly.pi-provenance.v1")
(def MEDIA-TYPE-PROVENANCE-JSON "application/vnd.loyly.cycle-provenance.v1+json")
(def MEDIA-TYPE-CYCLE-AUDIT-SQLITE "application/vnd.loyly.pi-cycle-audit.v1+sqlite3")
(def MEDIA-TYPE-SESSION-LINEAGE-SQLITE "application/vnd.loyly.pi-session-lineage.v1+sqlite3")
(def OCI-EMPTY-CONFIG-BYTES "{}")
(def OCI-EMPTY-CONFIG-DIGEST "sha256:44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a")

(def sha256-re #"^[0-9a-f]{64}$")
(def sha256-prefixed-re #"^sha256:[0-9a-f]{64}$")
(def commit40-re #"^[0-9a-f]{40}$")
(def cycle-re #"^[0-9]{2}$")
(def score-re #"^[0-9]+/[0-9]+$")
(def PANEL-OUTCOMES #{"ready-for-review" "not-ready" "skipped"})

(defn str-val [m k]
  (let [v (or (get m k) (get m (keyword (str/replace k "_" "-"))))]
    (when (string? v) (str/trim v))))

(defn assert-match! [v re msg]
  (sec/check! (and (string? v) (re-matches re v)) msg {:value v})
  v)

(defn validate-core-cycle-fields!
  "Validate the 8 canonical cycle attestation fields across labels, receipts, and provenance."
  [m prefix]
  (doseq [[k rule msg] [["cycle" cycle-re (str prefix " cycle must be two digits")]
                        ["slice" :non-blank (str prefix " requires a non-blank slice")]
                        ["source_commit" commit40-re (str prefix " source_commit must be 40 hex")]
                        ["candidate_sha256" sha256-re (str prefix " candidate_sha256 must be 64 hex")]
                        ["checklist_sha256" sha256-re (str prefix " checklist_sha256 must be 64 hex")]
                        ["scores_sha256" sha256-re (str prefix " scores_sha256 must be 64 hex")]
                        ["score" score-re (str prefix " score must be <passed>/<total>")]
                        ["panel_outcome" PANEL-OUTCOMES (str "invalid " prefix " panel_outcome")]]]
    (let [v (str-val m k)]
      (cond
        (= rule :non-blank) (sec/check! (some? (sec/non-blank v)) msg {:field k :value v})
        (set? rule) (sec/check! (contains? rule v) (str msg ": " v) {:field k :value v})
        :else (assert-match! v rule msg)))))

(defn- write-blob! [layout-dir hex write-fn]
  (let [blob-dir (plat/path layout-dir "blobs" "sha256")
        dst (plat/path blob-dir hex)]
    (plat/create-dirs blob-dir)
    (write-fn dst)
    {:digest (str "sha256:" hex) :hex hex :size (plat/size dst) :path dst}))

(defn write-blob-text! [layout-dir text]
  (write-blob! layout-dir (d/sha256-string text) #(plat/write-text % text)))

(defn write-blob-file! [layout-dir src-path]
  (write-blob! layout-dir (d/file-sha256 src-path) #(when-not (plat/exists? %) (plat/copy src-path %))))

(defn oci-layer [media-type blob title]
  (array-map "mediaType" media-type "digest" (:digest blob) "size" (:size blob)
             "annotations" (array-map "org.opencontainers.image.title" title)))

(defn upsert-oci-index! [layout-dir manifest-desc]
  (plat/create-dirs layout-dir)
  (plat/write-text (plat/path layout-dir "oci-layout")
                   (str (hjson/compact-json (array-map "imageLayoutVersion" "1.0.0")) "\n"))
  (let [index-path (plat/path layout-dir "index.json")
        existing (if (plat/regular-file? index-path)
                   (vec (remove #(= (get % "digest") (get manifest-desc "digest"))
                                (get (hjson/read-json (plat/read-text index-path)) "manifests" [])))
                   [])]
    (plat/write-text index-path
                     (str (hjson/compact-json (array-map "schemaVersion" 2
                                                         "mediaType" OCI-IMAGE-INDEX-MEDIA-TYPE
                                                         "manifests" (conj existing manifest-desc))) "\n"))))

(defn verify-blob! [layout-dir desc label]
  (let [digest (get desc "digest")
        expected-size (get desc "size")]
    (assert-match! digest sha256-prefixed-re (str label " digest must be sha256:<64-hex>"))
    (let [hex (subs digest 7)
          p (plat/path layout-dir "blobs" "sha256" hex)]
      (sec/check! (plat/regular-file? p) (str "missing OCI blob for " label ": " digest) {:digest digest :path p})
      (let [actual-hex (d/file-sha256 p)
            actual-size (plat/size p)]
        (sec/check! (= actual-hex hex) (str "OCI blob digest mismatch for " label ": expected " hex " got " actual-hex)
                    {:expected hex :actual actual-hex :path p})
        (sec/check! (or (not (integer? expected-size)) (= actual-size expected-size))
                    (str "OCI blob size mismatch for " label ": expected " expected-size " got " actual-size)
                    {:expected expected-size :actual actual-size :path p})
        {:path p :hex hex :digest digest :size actual-size}))))

(defn load-referrer-manifest!
  "Verify oci-layout/index.json, locate the latest referrer of `artifact-type`, and verify its empty config + subject."
  [layout-dir artifact-type label]
  (let [oci-layout-path (plat/path layout-dir "oci-layout")
        index-path (plat/path layout-dir "index.json")]
    (sec/check! (and (plat/regular-file? oci-layout-path) (plat/regular-file? index-path))
                (str "invalid OCI layout (missing oci-layout or index.json): " layout-dir) {:layout-dir layout-dir})
    (let [layout-meta (hjson/read-json (plat/read-text oci-layout-path))
          _ (sec/check! (= "1.0.0" (get layout-meta "imageLayoutVersion")) "unsupported oci-layout imageLayoutVersion" {:meta layout-meta})
          descs (filter #(= artifact-type (get % "artifactType"))
                        (get (hjson/read-json (plat/read-text index-path)) "manifests" []))]
      (sec/check! (seq descs) (str "OCI layout index.json has no loyly " label " referrer manifest") {:layout-dir layout-dir})
      (let [mblob (verify-blob! layout-dir (last descs) (str label " manifest"))
            manifest (hjson/read-json (plat/read-text (:path mblob)))
            _ (sec/check! (= artifact-type (get manifest "artifactType")) "manifest artifactType mismatch")
            cfg-blob (verify-blob! layout-dir (get manifest "config") "empty config")
            _ (sec/check! (= OCI-EMPTY-CONFIG-DIGEST (:digest cfg-blob))
                          (str label " empty config digest mismatch")
                          {:expected OCI-EMPTY-CONFIG-DIGEST :actual (:digest cfg-blob)})
            subject (get manifest "subject")]
        (assert-match! (get subject "digest") sha256-prefixed-re (str label " subject.digest must be sha256:<64-hex>"))
        {:mblob mblob :manifest manifest :subject subject}))))

(defn- sqlite-meta [{:keys [role title media-type blob snapshot-method]}]
  (array-map "role" role "title" title "mediaType" media-type
             "digest" (:digest blob) "size" (:size blob) "snapshot_method" snapshot-method))

(defn- validate-provenance-spec! [{:keys [layout-dir subject-digest subject-size cycle-sqlite session-sqlite] :as spec}]
  (sec/check! (some? (sec/non-blank (str layout-dir))) "provenance layout requires layout-dir")
  (validate-core-cycle-fields! spec "provenance")
  (assert-match! subject-digest sha256-prefixed-re "provenance subject_digest must be sha256:<64-hex>")
  (sec/check! (and (integer? subject-size) (pos? subject-size))
              "provenance subject_size must be a positive integer" {:subject-size subject-size})
  (doseq [[p role] (keep (fn [[p r]] (when p [p r]))
                         [[cycle-sqlite "cycle-audit.sqlite"] [session-sqlite "session-lineage.sqlite"]])]
    (sec/assert-sqlite-header! p)
    (sec/assert-no-secrets-in-file! p role)))

(defn- build-provenance-manifest [{:keys [cycle slice source-commit candidate-sha256 checklist-sha256 scores-sha256]}
                                  {:keys [empty-cfg subject-desc layers audit-blob session-blob]}]
  (let [annotations (cond-> (array-map "io.loyly.cycle" cycle "io.loyly.slice" slice
                                       "io.loyly.source-commit" source-commit
                                       "io.loyly.candidate-sha256" candidate-sha256
                                       "io.loyly.checklist-sha256" checklist-sha256
                                       "io.loyly.scores-sha256" scores-sha256
                                       "io.loyly.pi-audit-sqlite-sha256" (:hex audit-blob))
                      session-blob (assoc "io.loyly.pi-session-sqlite-sha256" (:hex session-blob)))]
    (array-map "schemaVersion" 2 "mediaType" OCI-IMAGE-MANIFEST-MEDIA-TYPE
               "artifactType" OCI-PROVENANCE-ARTIFACT-TYPE
               "config" (array-map "mediaType" OCI-EMPTY-CONFIG-MEDIA-TYPE
                                   "digest" (:digest empty-cfg) "size" (:size empty-cfg))
               "layers" layers "subject" subject-desc "annotations" annotations)))

(defn- build-provenance-doc [{:keys [cycle slice source-commit candidate-sha256 checklist-sha256 scores-sha256
                                     score panel-outcome models]} subject-desc sqlite-entries]
  (cond-> (array-map "schema" PROVENANCE-SCHEMA "cycle" cycle "slice" slice
                     "subject" subject-desc "source_commit" source-commit
                     "candidate_sha256" candidate-sha256 "checklist_sha256" checklist-sha256
                     "scores_sha256" scores-sha256 "score" score
                     "panel_outcome" panel-outcome "sqlite_artifacts" sqlite-entries)
    (seq models) (assoc "models" models)))

(defn write-provenance-layout!
  "Write an OCI 1.1 Image Layout referrer artifact binding Pi durable SQLite provenance
   (`cycle-sqlite`, optional `session-sqlite`) and `provenance.json` to a cycle image `subject`."
  [{:keys [layout-dir cycle subject-digest subject-size subject-media-type
           cycle-sqlite session-sqlite snapshot-method]
    :or {subject-media-type OCI-IMAGE-MANIFEST-MEDIA-TYPE snapshot-method "VACUUM INTO"}
    :as spec}]
  (validate-provenance-spec! spec)
  (let [empty-cfg (write-blob-text! layout-dir OCI-EMPTY-CONFIG-BYTES)
        audit-blob (write-blob-file! layout-dir cycle-sqlite)
        session-blob (when session-sqlite (write-blob-file! layout-dir session-sqlite))
        sqlite-entries (cond-> [(sqlite-meta {:role "cycle-audit" :title "cycle-audit.sqlite"
                                              :media-type MEDIA-TYPE-CYCLE-AUDIT-SQLITE
                                              :blob audit-blob :snapshot-method snapshot-method})]
                         session-blob
                         (conj (sqlite-meta {:role "session-lineage" :title "session-lineage.sqlite"
                                             :media-type MEDIA-TYPE-SESSION-LINEAGE-SQLITE
                                             :blob session-blob :snapshot-method snapshot-method})))
        subject-desc (array-map "mediaType" subject-media-type "digest" subject-digest "size" subject-size)
        prov-blob (write-blob-text! layout-dir (str (hjson/compact-json (build-provenance-doc spec subject-desc sqlite-entries)) "\n"))
        layers (cond-> [(oci-layer MEDIA-TYPE-PROVENANCE-JSON prov-blob "provenance.json")
                        (oci-layer MEDIA-TYPE-CYCLE-AUDIT-SQLITE audit-blob "cycle-audit.sqlite")]
                 session-blob (conj (oci-layer MEDIA-TYPE-SESSION-LINEAGE-SQLITE session-blob "session-lineage.sqlite")))
        manifest (build-provenance-manifest spec {:empty-cfg empty-cfg :subject-desc subject-desc
                                                  :layers layers :audit-blob audit-blob :session-blob session-blob})
        manifest-blob (write-blob-text! layout-dir (str (hjson/compact-json manifest) "\n"))
        manifest-desc (array-map "mediaType" OCI-IMAGE-MANIFEST-MEDIA-TYPE
                                 "artifactType" OCI-PROVENANCE-ARTIFACT-TYPE
                                 "digest" (:digest manifest-blob) "size" (:size manifest-blob)
                                 "annotations" (array-map "io.loyly.cycle" cycle "io.loyly.subject-digest" subject-digest))]
    (upsert-oci-index! layout-dir manifest-desc)
    (cond-> (array-map "schema" PROVENANCE-SCHEMA "layout_dir" (plat/absolutize layout-dir)
                       "provenance_manifest_digest" (:digest manifest-blob)
                       "subject_digest" subject-digest
                       "pi_audit_sqlite_sha256" (:hex audit-blob)
                       "provenance_json_sha256" (:hex prov-blob)
                       "layer_count" (count layers))
      session-blob (assoc "pi_session_sqlite_sha256" (:hex session-blob)))))

(defn- verify-provenance-layer! [layout-dir layer]
  (let [mt (get layer "mediaType")
        vb (verify-blob! layout-dir layer (or (get-in layer ["annotations" "org.opencontainers.image.title"]) mt))]
    (when (#{MEDIA-TYPE-CYCLE-AUDIT-SQLITE MEDIA-TYPE-SESSION-LINEAGE-SQLITE} mt)
      (sec/assert-sqlite-header! (:path vb))
      (sec/assert-no-secrets-in-file! (:path vb) mt))
    (assoc vb :media-type mt)))

(defn verify-provenance-layout
  "Verify an OCI 1.1 provenance referrer layout. Pass `{:require-sessions? true}` to require `session-lineage.sqlite`."
  ([layout-dir] (verify-provenance-layout layout-dir {}))
  ([layout-dir {:keys [require-sessions?]}]
   (let [{:keys [mblob manifest subject]} (load-referrer-manifest! layout-dir OCI-PROVENANCE-ARTIFACT-TYPE "pi-provenance")
         verified-layers (mapv #(verify-provenance-layer! layout-dir %) (get manifest "layers" []))
         by-mt (into {} (map (juxt :media-type identity)) verified-layers)
         prov-layer (get by-mt MEDIA-TYPE-PROVENANCE-JSON)
         audit-layer (get by-mt MEDIA-TYPE-CYCLE-AUDIT-SQLITE)
         session-layer (get by-mt MEDIA-TYPE-SESSION-LINEAGE-SQLITE)]
     (sec/check! (and prov-layer audit-layer) "provenance manifest must include provenance.json and cycle-audit.sqlite layers")
     (when require-sessions?
       (sec/check! (some? session-layer)
                   "provenance manifest is missing required session-lineage.sqlite layer (--require-sessions)"
                   {:layout-dir layout-dir}))
     (let [prov-doc (hjson/read-json (plat/read-text (:path prov-layer)))]
       (sec/check! (= PROVENANCE-SCHEMA (get prov-doc "schema")) "provenance.json schema mismatch")
       (sec/check! (= (get-in prov-doc ["subject" "digest"]) (get subject "digest"))
                   "provenance.json subject.digest differs from manifest subject.digest")
       (sec/check! (= (:hex audit-layer) (get-in manifest ["annotations" "io.loyly.pi-audit-sqlite-sha256"]))
                   "manifest annotation io.loyly.pi-audit-sqlite-sha256 differs from blob")
       (cond-> (array-map "ok" true "schema" PROVENANCE-SCHEMA
                          "cycle" (get prov-doc "cycle") "slice" (get prov-doc "slice")
                          "provenance_manifest_digest" (:digest mblob)
                          "subject_digest" (get subject "digest")
                          "pi_audit_sqlite_sha256" (:hex audit-layer)
                          "has_session_lineage" (boolean session-layer)
                          "layer_count" (count verified-layers))
         session-layer (assoc "pi_session_sqlite_sha256" (:hex session-layer)))))))
