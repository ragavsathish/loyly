(ns loyly.oci.study
  "OCI 1.1 qualitative coding study (REFI-QDA .qdpx / .qdc) referrer writer & verifier (.cljc)."
  (:require [loyly.hjson :as hjson]
            [loyly.oci.layout :as lay]
            [loyly.oci.secrets :as sec]
            [loyly.platform :as plat]))

(def STUDY-SCHEMA "loyly.qualitative-study.v1")
(def OCI-STUDY-ARTIFACT-TYPE "application/vnd.loyly.qualitative-study.v1")
(def MEDIA-TYPE-STUDY-META-JSON "application/vnd.loyly.qualitative-study-meta.v1+json")
(def MEDIA-TYPE-QDPX "application/vnd.refi-qda.qdpx+zip")
(def MEDIA-TYPE-QDC "application/vnd.refi-qda.qdc+xml")

(defn- assert-non-empty-file! [path label]
  (sec/check! (and (string? path) (plat/regular-file? path))
              (str "qualitative study " label " does not exist: " path) {:path path})
  (sec/check! (pos? (plat/size path))
              (str "qualitative study " label " is empty: " path) {:path path}))

(defn- validate-study-write-spec! [{:keys [layout-dir study-id subject-digest subject-size qdpx-file qdc-file cycle]}]
  (sec/check! (some? (sec/non-blank (str layout-dir))) "qualitative study layout requires layout-dir")
  (sec/check! (some? (sec/non-blank study-id)) "qualitative study requires non-blank study-id")
  (when cycle (lay/assert-match! cycle lay/cycle-re "qualitative study cycle must be two digits"))
  (lay/assert-match! subject-digest lay/sha256-prefixed-re "qualitative study subject_digest must be sha256:<64-hex>")
  (sec/check! (and (integer? subject-size) (pos? subject-size))
              "qualitative study subject_size must be a positive integer" {:subject-size subject-size})
  (assert-non-empty-file! qdpx-file "qdpx_file")
  (when qdc-file (assert-non-empty-file! qdc-file "qdc_file")))

(defn- build-study-meta-doc [{:keys [study-id cycle subject-desc qdpx-blob qdc-blob summary]}]
  (cond-> (array-map "schema" STUDY-SCHEMA
                     "study_id" study-id
                     "subject" subject-desc
                     "qdpx_layer" (array-map "mediaType" MEDIA-TYPE-QDPX
                                             "title" (str study-id ".qdpx")
                                             "digest" (:digest qdpx-blob)
                                             "size" (:size qdpx-blob)))
    cycle (assoc "cycle" cycle)
    qdc-blob (assoc "qdc_layer" (array-map "mediaType" MEDIA-TYPE-QDC
                                           "title" (str study-id ".qdc")
                                           "digest" (:digest qdc-blob)
                                           "size" (:size qdc-blob)))
    (map? summary) (assoc "summary" summary)))

(defn- build-study-manifest [{:keys [study-id cycle qdpx-blob empty-cfg layers subject-desc]}]
  (let [annotations (cond-> (array-map "io.loyly.study-id" study-id
                                       "io.loyly.qdpx-sha256" (:hex qdpx-blob))
                      cycle (assoc "io.loyly.cycle" cycle))]
    (array-map "schemaVersion" 2
               "mediaType" lay/OCI-IMAGE-MANIFEST-MEDIA-TYPE
               "artifactType" OCI-STUDY-ARTIFACT-TYPE
               "config" (array-map "mediaType" lay/OCI-EMPTY-CONFIG-MEDIA-TYPE
                                   "digest" (:digest empty-cfg)
                                   "size" (:size empty-cfg))
               "layers" layers
               "subject" subject-desc
               "annotations" annotations)))

(defn write-study-layout!
  "Write an OCI 1.1 referrer storing a REFI-QDA .qdpx archive (+ optional .qdc codebook) bound to subject."
  [{:keys [layout-dir study-id cycle subject-digest subject-size subject-media-type qdpx-file qdc-file summary]
    :or {subject-media-type lay/OCI-IMAGE-MANIFEST-MEDIA-TYPE}
    :as spec}]
  (validate-study-write-spec! spec)
  (let [empty-cfg (lay/write-blob-text! layout-dir lay/OCI-EMPTY-CONFIG-BYTES)
        qdpx-blob (lay/write-blob-file! layout-dir qdpx-file)
        qdc-blob (when qdc-file (lay/write-blob-file! layout-dir qdc-file))
        subject-desc (array-map "mediaType" subject-media-type "digest" subject-digest "size" subject-size)
        meta-doc (build-study-meta-doc {:study-id study-id :cycle cycle :subject-desc subject-desc
                                        :qdpx-blob qdpx-blob :qdc-blob qdc-blob :summary summary})
        meta-blob (lay/write-blob-text! layout-dir (str (hjson/compact-json meta-doc) "\n"))
        layers (cond-> [(lay/oci-layer MEDIA-TYPE-STUDY-META-JSON meta-blob "study-meta.json")
                        (lay/oci-layer MEDIA-TYPE-QDPX qdpx-blob (str study-id ".qdpx"))]
                 qdc-blob (conj (lay/oci-layer MEDIA-TYPE-QDC qdc-blob (str study-id ".qdc"))))
        manifest (build-study-manifest {:study-id study-id :cycle cycle :qdpx-blob qdpx-blob
                                        :empty-cfg empty-cfg :layers layers :subject-desc subject-desc})
        manifest-blob (lay/write-blob-text! layout-dir (str (hjson/compact-json manifest) "\n"))
        manifest-desc (array-map "mediaType" lay/OCI-IMAGE-MANIFEST-MEDIA-TYPE
                                 "artifactType" OCI-STUDY-ARTIFACT-TYPE
                                 "digest" (:digest manifest-blob)
                                 "size" (:size manifest-blob)
                                 "annotations" (cond-> (array-map "io.loyly.study-id" study-id
                                                                  "io.loyly.subject-digest" subject-digest)
                                                 cycle (assoc "io.loyly.cycle" cycle)))]
    (lay/upsert-oci-index! layout-dir manifest-desc)
    (cond-> (array-map "schema" STUDY-SCHEMA
                       "layout_dir" (plat/absolutize layout-dir)
                       "study_id" study-id
                       "study_manifest_digest" (:digest manifest-blob)
                       "subject_digest" subject-digest
                       "qdpx_digest" (:digest qdpx-blob)
                       "qdpx_sha256" (:hex qdpx-blob)
                       "qdpx_size_bytes" (:size qdpx-blob)
                       "layer_count" (count layers))
      qdc-blob (assoc "qdc_digest" (:digest qdc-blob) "qdc_sha256" (:hex qdc-blob)))))

(defn- verify-study-layer! [layout-dir layer]
  (let [mt (get layer "mediaType")
        title (or (get-in layer ["annotations" "org.opencontainers.image.title"]) mt)
        vb (lay/verify-blob! layout-dir layer title)]
    (when (= mt MEDIA-TYPE-QDC)
      (sec/assert-no-secrets-in-file! (:path vb) title))
    (assoc vb :media-type mt)))

(defn verify-study-layout
  "Verify an OCI 1.1 qualitative study referrer layout: index, manifest, empty config, metadata, and blobs."
  [layout-dir]
  (let [{:keys [mblob manifest subject]} (lay/load-referrer-manifest! layout-dir OCI-STUDY-ARTIFACT-TYPE "qualitative-study")
        ann (get manifest "annotations")
        verified-layers (mapv #(verify-study-layer! layout-dir %) (get manifest "layers" []))
        by-mt (into {} (map (juxt :media-type identity)) verified-layers)
        meta-layer (get by-mt MEDIA-TYPE-STUDY-META-JSON)
        qdpx-layer (get by-mt MEDIA-TYPE-QDPX)
        qdc-layer (get by-mt MEDIA-TYPE-QDC)]
    (sec/check! (and meta-layer qdpx-layer)
                "qualitative-study manifest must include study-meta.json and .qdpx layers")
    (let [meta-doc (hjson/read-json (plat/read-text (:path meta-layer)))]
      (sec/check! (= STUDY-SCHEMA (get meta-doc "schema")) "study-meta.json schema mismatch")
      (sec/check! (= (:digest qdpx-layer) (get-in meta-doc ["qdpx_layer" "digest"]))
                  "study-meta.json qdpx_layer.digest differs from blob")
      (sec/check! (= (:hex qdpx-layer) (get ann "io.loyly.qdpx-sha256"))
                  "manifest annotation io.loyly.qdpx-sha256 differs from blob")
      (when qdc-layer
        (sec/check! (= (:digest qdc-layer) (get-in meta-doc ["qdc_layer" "digest"]))
                    "study-meta.json qdc_layer.digest differs from blob"))
      (cond-> (array-map "verified" true
                         "study_id" (get meta-doc "study_id")
                         "study_manifest_digest" (:digest mblob)
                         "subject_digest" (get subject "digest")
                         "qdpx_digest" (:digest qdpx-layer)
                         "qdpx_sha256" (:hex qdpx-layer)
                         "layer_count" (count verified-layers))
        qdc-layer (assoc "qdc_digest" (:digest qdc-layer) "qdc_sha256" (:hex qdc-layer))))))
