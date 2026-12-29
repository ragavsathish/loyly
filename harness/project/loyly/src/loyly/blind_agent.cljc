(ns loyly.blind-agent
  "Fresh Pi process adapter for the refusal blind review (.cljc).

  Port of harness/pi-durable/blind-agent-adapter.mjs. Only the two blind text
  files (question.txt, refusal.txt) are placed in the room; the builder host's
  launch receipt supplies process provenance."
  (:require [clojure.string :as str]
            [loyly.blind-review :as blind]
            [loyly.builder-adapter :as builder]
            [loyly.digest :as d]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]
            [loyly.receipt-fields :as fields]))

(def ^:private ROOM-FILES ["question.txt" "refusal.txt"])

(defn- room-file-matches? [packet-dir out n]
  (let [p (plat/path out n)]
    (and (= :file (plat/lstat-kind p))
         (plat/bytes-equal? (plat/read-bytes p)
                            (plat/read-bytes (plat/path packet-dir n))))))

(defn- verify-blind-agent-room! [packet-dir out]
  (let [present (sort (map plat/file-name (plat/list-dir out)))]
    (when-not (and (= present ROOM-FILES)
                   (every? #(room-file-matches? packet-dir out %) ROOM-FILES))
      (throw (ex-info "blind agent room contains more than the exact refusal and question"
                      {:out out})))))

(defn prepare-blind-agent-room
  "Create (if absent) and verify a sealed blind agent room containing only
   question.txt and refusal.txt matching packet-dir."
  [{:keys [packet-dir out]}]
  (when-not (plat/exists? out)
    (plat/create-dirs out)
    (doseq [n ROOM-FILES]
      (plat/copy (plat/path packet-dir n) (plat/path out n))))
  (verify-blind-agent-room! packet-dir out)
  {:room-sha256 (d/sha256-string
                 (str/join "\u0000"
                           (map #(str % "\u0000" (d/file-sha256 (plat/path out %)))
                                ROOM-FILES)))})

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- verify-blind-agent-inputs!
  [{:keys [instruction instruction-sha256 command command-sha256 image image-sha256 settings settings-sha256]}]
  (doseq [[p expected] [[instruction instruction-sha256]
                        [command command-sha256]
                        [(plat/path image "manifest.json") image-sha256]
                        [settings settings-sha256]]]
    (check! (= (d/file-sha256 p) expected)
            (str "blind agent input digest differs: " p) {:path p}))
  (let [selected-tools (get (hjson/read-json (plat/read-text settings)) "defaultTools")]
    (check! (= ["read"] selected-tools)
            "blind agent may receive only the read tool" {:defaultTools selected-tools})))

(defn- verify-launch-receipt!
  [{:keys [receipt session-id model room instruction-sha256 settings-sha256 image-sha256]}]
  (check! (and (= (get receipt "session_id") session-id)
               (= (get receipt "model") model)
               (= (get receipt "room") room)
               (= (get receipt "instruction_sha256") instruction-sha256)
               (= (get receipt "pi_settings_sha256") settings-sha256)
               (= (get receipt "image_manifest_sha256") image-sha256))
          "blind agent launch receipt differs from pinned inputs" {:receipt receipt}))

(defn- build-blind-review-response
  [{:keys [packet packet-sha256 packet-dir model session-id room-sha256 result]}]
  (let [stdout-path (plat/path (plat/parent (:receipt result)) "pi.stdout")
        answer (str/trim (plat/read-text stdout-path))
        refusal (plat/read-text (plat/path packet-dir "refusal.txt"))
        parsed (loyly/parse-blind-agent-answer answer refusal)]
    {:review (array-map
              "schema" loyly/BLIND_RESPONSE
              "packet_sha256" packet-sha256
              "reviewer_kind" "agent"
              "reviewer" (str "Pi " model " session " session-id)
              "had_not_read_configuration" true
              "saw_only_refusal" true
              "answer" answer
              "verdict" (:verdict parsed)
              "reason" (:reason parsed)
              "reviewed_at" (plat/now-ms)
              "launch_receipt_sha256" (d/file-sha256 (:receipt result))
              "agent_output_sha256" (d/file-sha256 stdout-path)
              "blind_room_sha256" room-sha256)
     :request (:request parsed)
     :reconciled (:reconciled result)
     :launch-receipt (:receipt result)
     :candidate-sha256 (get packet "candidate_sha256")}))

(defn run-blind-agent
  "Verify pinned inputs and settings, run the blind review agent via :launch-fn
   (defaults to loyly.builder-adapter/run-builder), check room immutability and
   launch receipt, and parse the one-line refusal answer."
  [{:keys [packet-dir grading-room room instruction command image settings model
           evidence-dir state-root session-id instruction-sha256
           image-sha256 settings-sha256 launch-fn spawn-fn]
    :as opts}]
  (let [{:keys [packet packet-sha256]}
        (blind/verify-blind-review-packet {:packet-dir packet-dir :grading-room grading-room})
        _ (verify-blind-agent-inputs! opts)
        {:keys [room-sha256]} (prepare-blind-agent-room {:packet-dir packet-dir :out room})
        result ((or launch-fn builder/run-builder)
                {:command command :room room :instruction instruction :image image
                 :evidence-dir evidence-dir :session-id session-id :model model
                 :state-root state-root :pi-settings settings
                 :room-label "the blind refusal review room"
                 :prompt "Read the two room files and answer in the required one-line format."
                 :spawn-fn spawn-fn})]
    (check! (zero? (:exit result)) (str "blind agent process exited " (:exit result)) result)
    (verify-launch-receipt!
     {:receipt (fields/parse-fields (plat/read-text (:receipt result)))
      :session-id session-id :model model :room room
      :instruction-sha256 instruction-sha256 :settings-sha256 settings-sha256 :image-sha256 image-sha256})
    (check! (= (:room-sha256 (prepare-blind-agent-room {:packet-dir packet-dir :out room})) room-sha256)
            "blind agent room changed during review" {:room room})
    (build-blind-review-response
     {:packet packet :packet-sha256 packet-sha256 :packet-dir packet-dir
      :model model :session-id session-id :room-sha256 room-sha256 :result result})))
