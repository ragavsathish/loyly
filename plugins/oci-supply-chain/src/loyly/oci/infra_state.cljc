(ns loyly.oci.infra-state
  "OCI 1.1 infra-state referrer layers (Terraform, Pulumi, K8s, CDK) and ORAS CLI operations (.cljc)."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.oci.layout :as lay]
            [loyly.oci.secrets :as sec]
            [loyly.platform :as plat]))

(def INFRA-STATE-SCHEMA "loyly.infra-state.v1")
(def OCI-INFRA-STATE-ARTIFACT-TYPE "application/vnd.loyly.infra-state.v1")
(def MEDIA-TYPE-INFRA-STATE-META-JSON "application/vnd.loyly.infra-state-meta.v1+json")

(def INFRA-STATE-ENGINES
  "Supported IaC / orchestrator state engines packaged as OCI 1.1 referrer layers."
  {"pulumi"            {:media-type "application/vnd.loyly.infra-state.pulumi.v1+json"
                        :title "pulumi-state.json" :format :json :tool "Pulumi"}
   "terraform"         {:media-type "application/vnd.loyly.infra-state.terraform.v1+json"
                        :title "terraform.tfstate" :format :json :tool "Terraform"}
   "kubernetes-sqlite" {:media-type "application/vnd.loyly.infra-state.k8s-sqlite.v1+sqlite3"
                        :title "k8s-state.sqlite" :format :sqlite :tool "Kubernetes"}
   "kubernetes-etcd"   {:media-type "application/vnd.loyly.infra-state.k8s-etcd.v1+octet-stream"
                        :title "etcd-snapshot.db" :format :binary :tool "etcd"}
   "aws-cdk"           {:media-type "application/vnd.loyly.infra-state.aws-cdk.v1+json"
                        :title "cdk-state.json" :format :json :tool "AWS-CDK"}})

(defn- engine-spec! [engine]
  (let [e (some-> engine sec/non-blank str/lower-case)
        spec (get INFRA-STATE-ENGINES e)]
    (sec/check! (some? spec)
                (str "unsupported infra_engine: " engine " (expected "
                     (str/join "|" (sort (keys INFRA-STATE-ENGINES))) ")")
                {:engine engine})
    (assoc spec :engine e)))

(defn- validate-infra-state-file! [state-file {:keys [engine format title]}]
  (sec/check! (plat/regular-file? state-file) (str "infra state file does not exist: " state-file) {:path state-file})
  (sec/check! (pos? (plat/size state-file)) (str "infra state file is empty: " state-file) {:path state-file})
  (case format
    :sqlite (sec/assert-sqlite-header! state-file)
    :json (let [parsed (hjson/read-json (plat/read-text state-file))]
            (sec/check! (map? parsed) (str engine " state file must contain a JSON object") {:engine engine}))
    :binary nil)
  (sec/assert-no-secrets-in-file! state-file title))

(defn- build-infra-meta-doc [{:keys [espec stack-name subject-desc redacted snapshot-method state-blob cycle slice summary]}]
  (cond-> (array-map "schema" INFRA-STATE-SCHEMA "engine" (:engine espec)
                     "tool" (:tool espec) "stack" stack-name "subject" subject-desc
                     "redacted" (boolean redacted) "snapshot_method" snapshot-method
                     "state_layer" (array-map "mediaType" (:media-type espec) "title" (:title espec)
                                              "digest" (:digest state-blob) "size" (:size state-blob)))
    cycle (assoc "cycle" cycle)
    (sec/non-blank slice) (assoc "slice" (sec/non-blank slice))
    (map? summary) (assoc "summary" summary)))

(defn- build-infra-manifest [{:keys [espec stack-name state-blob cycle slice empty-cfg layers subject-desc]}]
  (let [annotations (cond-> (array-map "io.loyly.infra-engine" (:engine espec)
                                       "io.loyly.infra-stack" stack-name
                                       "io.loyly.infra-state-media-type" (:media-type espec)
                                       "io.loyly.infra-state-sha256" (:hex state-blob))
                      cycle (assoc "io.loyly.cycle" cycle)
                      (sec/non-blank slice) (assoc "io.loyly.slice" (sec/non-blank slice)))]
    (array-map "schemaVersion" 2 "mediaType" lay/OCI-IMAGE-MANIFEST-MEDIA-TYPE
               "artifactType" OCI-INFRA-STATE-ARTIFACT-TYPE
               "config" (array-map "mediaType" lay/OCI-EMPTY-CONFIG-MEDIA-TYPE
                                   "digest" (:digest empty-cfg) "size" (:size empty-cfg))
               "layers" layers "subject" subject-desc "annotations" annotations)))

(defn- validate-infra-write-spec! [{:keys [layout-dir cycle subject-digest subject-size state-file]} espec]
  (sec/check! (some? (sec/non-blank (str layout-dir))) "infra state layout requires layout-dir")
  (when cycle (lay/assert-match! cycle lay/cycle-re "infra state cycle must be two digits"))
  (lay/assert-match! subject-digest lay/sha256-prefixed-re "infra state subject_digest must be sha256:<64-hex>")
  (sec/check! (and (integer? subject-size) (pos? subject-size))
              "infra state subject_size must be a positive integer" {:subject-size subject-size})
  (validate-infra-state-file! state-file espec))

(defn write-infra-state-layout!
  "Write an OCI 1.1 referrer artifact storing an infrastructure state snapshot bound to `subject`."
  [{:keys [layout-dir engine stack cycle slice subject-digest subject-size subject-media-type
           state-file redacted snapshot-method summary]
    :or {subject-media-type lay/OCI-IMAGE-MANIFEST-MEDIA-TYPE redacted false snapshot-method "direct"}
    :as spec}]
  (let [{:keys [media-type title] eng :engine :as espec} (engine-spec! engine)
        stack-name (or (sec/non-blank stack) "default")]
    (validate-infra-write-spec! spec espec)
    (let [empty-cfg (lay/write-blob-text! layout-dir lay/OCI-EMPTY-CONFIG-BYTES)
          state-blob (lay/write-blob-file! layout-dir state-file)
          subject-desc (array-map "mediaType" subject-media-type "digest" subject-digest "size" subject-size)
          state-layer (array-map "mediaType" media-type "digest" (:digest state-blob) "size" (:size state-blob)
                                 "annotations" (array-map "org.opencontainers.image.title" title
                                                          "io.loyly.infra-engine" eng "io.loyly.infra-stack" stack-name))
          meta-doc (build-infra-meta-doc {:espec espec :stack-name stack-name :subject-desc subject-desc
                                          :redacted redacted :snapshot-method snapshot-method
                                          :state-blob state-blob :cycle cycle :slice slice :summary summary})
          meta-blob (lay/write-blob-text! layout-dir (str (hjson/compact-json meta-doc) "\n"))
          layers [(lay/oci-layer MEDIA-TYPE-INFRA-STATE-META-JSON meta-blob "infra-state-meta.json") state-layer]
          manifest (build-infra-manifest {:espec espec :stack-name stack-name :state-blob state-blob
                                          :cycle cycle :slice slice :empty-cfg empty-cfg
                                          :layers layers :subject-desc subject-desc})
          manifest-blob (lay/write-blob-text! layout-dir (str (hjson/compact-json manifest) "\n"))
          manifest-desc (array-map "mediaType" lay/OCI-IMAGE-MANIFEST-MEDIA-TYPE
                                   "artifactType" OCI-INFRA-STATE-ARTIFACT-TYPE
                                   "digest" (:digest manifest-blob) "size" (:size manifest-blob)
                                   "annotations" (cond-> (array-map "io.loyly.infra-engine" eng
                                                                    "io.loyly.infra-stack" stack-name
                                                                    "io.loyly.subject-digest" subject-digest)
                                                   cycle (assoc "io.loyly.cycle" cycle)))]
      (lay/upsert-oci-index! layout-dir manifest-desc)
      (array-map "schema" INFRA-STATE-SCHEMA "layout_dir" (plat/absolutize layout-dir)
                 "engine" eng "tool" (:tool espec) "stack" stack-name "redacted" (boolean redacted)
                 "infra_state_manifest_digest" (:digest manifest-blob) "subject_digest" subject-digest
                 "infra_state_media_type" media-type "infra_state_digest" (:digest state-blob)
                 "infra_state_sha256" (:hex state-blob) "infra_state_size_bytes" (:size state-blob)
                 "infra_state_title" title "layer_count" (count layers)))))

(defn- verify-infra-layer! [layout-dir espec layer]
  (let [mt (get layer "mediaType")
        vb (lay/verify-blob! layout-dir layer (or (get-in layer ["annotations" "org.opencontainers.image.title"]) mt))]
    (when (= mt (:media-type espec))
      (validate-infra-state-file! (:path vb) espec))
    (assoc vb :media-type mt)))

(defn verify-infra-state-layout
  "Verify an OCI 1.1 infra-state referrer layout: index, manifest, empty config, metadata, and secret hygiene."
  [layout-dir]
  (let [{:keys [mblob manifest subject]} (lay/load-referrer-manifest! layout-dir OCI-INFRA-STATE-ARTIFACT-TYPE "infra-state")
        ann (get manifest "annotations")
        espec (engine-spec! (get ann "io.loyly.infra-engine"))
        verified-layers (mapv #(verify-infra-layer! layout-dir espec %) (get manifest "layers" []))
        by-mt (into {} (map (juxt :media-type identity)) verified-layers)
        meta-layer (get by-mt MEDIA-TYPE-INFRA-STATE-META-JSON)
        state-layer (get by-mt (:media-type espec))]
    (sec/check! (and meta-layer state-layer)
                (str "infra-state manifest must include meta and " (:media-type espec) " layers"))
    (let [meta-doc (hjson/read-json (plat/read-text (:path meta-layer)))]
      (sec/check! (= INFRA-STATE-SCHEMA (get meta-doc "schema")) "infra-state-meta.json schema mismatch")
      (sec/check! (= (:engine espec) (get meta-doc "engine")) "infra-state-meta.json engine mismatch")
      (sec/check! (= (:digest state-layer) (get-in meta-doc ["state_layer" "digest"]))
                  "infra-state-meta.json state_layer.digest differs from blob")
      (sec/check! (= (:hex state-layer) (get ann "io.loyly.infra-state-sha256"))
                  "manifest annotation io.loyly.infra-state-sha256 differs from blob")
      (array-map "ok" true "schema" INFRA-STATE-SCHEMA "engine" (:engine espec)
                 "tool" (:tool espec) "stack" (get meta-doc "stack")
                 "redacted" (boolean (get meta-doc "redacted"))
                 "infra_state_manifest_digest" (:digest mblob) "subject_digest" (get subject "digest")
                 "infra_state_media_type" (:media-type espec) "infra_state_digest" (:digest state-layer)
                 "infra_state_sha256" (:hex state-layer) "infra_state_size_bytes" (:size state-layer)
                 "layer_count" (count verified-layers)))))

;; ---- ORAS CLI OCI 1.1 referrer operations ----------------------------------

(defn- require-oras! []
  (or (sec/find-tool "oras")
      (throw (ex-info "oras CLI not found in PATH or ~/.local/bin; install oras v1.2+" {}))))

(defn- check-oras-exit! [res op]
  (when-not (zero? (:exit res))
    (throw (ex-info (str "oras " op " failed: " (str/trim (str (:err res) " " (:out res)))) res))))

(defn oras-discover
  "Discover OCI 1.1 referrers on a registry ref or local OCI layout (`:oci-layout? true`) via `oras discover`."
  [{:keys [target oci-layout? artifact-type]}]
  (let [oras (require-oras!)
        _ (sec/check! (some? (sec/non-blank target)) "oras-discover requires a target reference")
        cmd (cond-> [oras "discover" "--format" "json"]
              oci-layout? (conj "--oci-layout")
              (sec/non-blank artifact-type) (into ["--artifact-type" artifact-type])
              true (conj (str target)))
        res (plat/exec-sync cmd)]
    (check-oras-exit! res "discover")
    (let [parsed (hjson/read-json (:out res))]
      {"schema" "loyly.oras-discover.v1" "target" target "oci_layout" (boolean oci-layout?)
       "referrers" (or (get parsed "referrers") (get parsed "manifests") []) "raw" parsed})))

(defn- prepare-oras-file-arg [f]
  (let [p (plat/absolutize (or (get f "path") (:path f)))
        mt (or (get f "media_type") (:media-type f))]
    (sec/check! (plat/regular-file? p) (str "attach file not found: " p))
    (sec/assert-no-secrets-in-file! p (plat/file-name p))
    (if (sec/non-blank mt) (str (plat/file-name p) ":" mt) (plat/file-name p))))

(defn- validate-oras-attach! [layout-abs subject artifact-type files]
  (sec/check! (plat/directory? layout-abs) (str "OCI layout directory not found: " layout-abs))
  (sec/check! (some? (sec/non-blank subject)) "oras-attach requires a subject tag or @sha256:... digest")
  (sec/check! (some? (sec/non-blank artifact-type)) "oras-attach requires artifact_type")
  (sec/check! (seq files) "oras-attach requires at least one file entry {:path :media_type}"))

(defn oras-attach-layout!
  "Attach one or more files as an OCI 1.1 referrer inside a local OCI layout via `oras attach --oci-layout`."
  [{:keys [layout-dir subject artifact-type annotations files]}]
  (let [oras (require-oras!)
        layout-abs (plat/absolutize layout-dir)
        _ (validate-oras-attach! layout-abs subject artifact-type files)
        target (str layout-abs (when-not (str/starts-with? subject "@") ":") subject)
        file-args (mapv prepare-oras-file-arg files)
        work-dir (plat/parent (plat/absolutize (or (get (first files) "path") (:path (first files)))))
        cmd (cond-> [oras "attach" "--oci-layout" "--artifact-type" artifact-type]
              (seq annotations) (into (mapcat (fn [[k v]] ["--annotation" (str (name k) "=" v)]) annotations))
              true (conj target)
              true (into file-args))
        res (plat/exec-sync cmd {:dir work-dir})]
    (check-oras-exit! res "attach")
    {"schema" "loyly.oras-attach.v1" "layout_dir" layout-abs "subject" subject
     "artifact_type" artifact-type
     "manifest_digest" (second (re-find #"Digest:\s*(sha256:[0-9a-f]{64})" (str (:out res) "\n" (:err res))))
     "output" (str/trim (:out res))}))

(defn oras-push-referrers!
  "Copy an OCI image and its OCI 1.1 referrers from a local OCI layout to a remote registry via `oras cp -r`."
  [{:keys [layout-ref target-ref]}]
  (let [oras (require-oras!)
        _ (sec/check! (and (sec/non-blank layout-ref) (sec/non-blank target-ref))
                      "oras-push-referrers! requires layout_ref (<layout-dir>:<ref>) and target_ref")
        res (plat/exec-sync [oras "cp" "-r" "--from-oci-layout" layout-ref target-ref])]
    (check-oras-exit! res "cp")
    {"schema" "loyly.oras-push.v1" "from_oci_layout" layout-ref
     "target" target-ref "output" (str/trim (:out res))}))
