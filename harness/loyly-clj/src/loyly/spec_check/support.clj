(ns loyly.spec-check.support
  "Shared assertion helpers and isolated git/contract fixtures for loyly.spec-check."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.gen-checklist :as checklist]
            [loyly.hjson :as hjson]))

(defn hex [n ch] (apply str (repeat n ch)))

(defn with-temp-dir [f]
  (let [tmp (fs/create-temp-dir {:prefix "loyly-spec-"})]
    (try (f (str tmp)) (finally (fs/delete-tree tmp)))))

(defn git! [dir & args]
  (let [{:keys [exit out err]} @(p/process (into ["git" "-C" (str dir)] args) {:out :string :err :string})]
    (when-not (zero? exit)
      (throw (ex-info (str "git failed: " (str/join " " args) " -> " err) {:dir dir :args args :exit exit :err err})))
    (str/trim out)))

(defn write-file! [path content]
  (fs/create-dirs (fs/parent path))
  (spit (str path) content :encoding "UTF-8")
  (str path))

(defn init-git-repo! [dir files-map]
  (fs/create-dirs dir)
  (git! dir "init" "-q")
  (git! dir "config" "user.name" "Loyly Spec")
  (git! dir "config" "user.email" "spec@loyly.test")
  (doseq [[rel content] files-map] (write-file! (fs/path dir rel) content))
  (git! dir "add" "-A")
  (git! dir "commit" "-q" "-m" "fixture")
  (git! dir "rev-parse" "HEAD"))

(defn assert! [pred msg]
  (when-not pred (throw (ex-info (str "assertion failed: " msg) {}))))

(defn assert-all! [checks]
  (doseq [[pred msg] checks] (assert! pred msg)))

(defn assert-throws! [f pattern msg]
  (let [thrown (try (f) nil (catch Exception e e))
        _ (assert! thrown (str "expected failure (" msg ") but succeeded"))
        m (or (ex-message thrown) (str thrown))]
    (assert! (or (nil? pattern) (boolean (re-find pattern m)))
             (str "unexpected error message for " msg ": " m))
    thrown))

(defn assert-throws-all! [cases]
  (doseq [[f pattern msg] cases] (assert-throws! f pattern msg)))

(defn make-pinned-live-fixture!
  "Build isolated clean controller + source git repos and a valid live-run v1 contract."
  [tmp repo]
  (let [schemas-dir (str (fs/path repo "harness" "schemas"))
        instructions-dir (str (fs/path repo "harness" "instructions"))
        spec-rel "docs/plan/01-booking-core/spec.feature"
        controller (str (fs/path tmp "controller"))
        source (str (fs/path tmp "source"))
        scratch (str (fs/path tmp "scratch"))
        image (str (fs/path tmp "image"))
        wrapper (write-file! (fs/path tmp "bin" "wrapper.sh") "#!/bin/sh\nexit 0\n")
        settings (write-file! (fs/path tmp "settings.json") "{}\n")
        kernel (write-file! (fs/path image "vmlinux") "dummy-kernel\n")
        manifest (write-file! (fs/path image "manifest.json")
                              (str (hjson/compact-json {"assets" {"kernel" "vmlinux"}
                                                        "checksums" {"kernel" (d/file-sha256 kernel)}}) "\n"))
        controller-head (init-git-repo! controller {"README.md" "controller\n"})
        source-head (init-git-repo! source {spec-rel (slurp (str (fs/path repo spec-rel)) :encoding "UTF-8")})
        checklist-tmp (str (fs/path tmp "derived-checklist.json"))
        _ (checklist/generate {:root source :out checklist-tmp})
        w-sha (d/file-sha256 wrapper)
        s-sha (d/file-sha256 settings)
        i-sha (d/file-sha256 manifest)
        schema-sha #(d/file-sha256 (str (fs/path schemas-dir %)))
        instr-sha #(d/file-sha256 (str (fs/path instructions-dir %)))
        agent-base {"command" wrapper "command_sha256" w-sha "image" image "image_sha256" i-sha}
        config {"schema" "loyly.pi-live-run.v1" "run_id" "spec-check-01" "score_cycle" "02"
                "controller_commit" controller-head "scratch" scratch
                "source" {"repo" source "commit" source-head
                          "checklist_sha256" (d/file-sha256 checklist-tmp)
                          "specs" [{"file" spec-rel "sha256" (d/file-sha256 (str (fs/path source spec-rel)))}]}
                "builder" (assoc agent-base "model" "openai-codex/builder-test"
                                 "instruction_sha256" (instr-sha "builder-instruction.md"))
                "grader" (assoc agent-base "model" "anthropic/grader-test"
                                "instruction_sha256" (instr-sha "grader-instruction-01.md")
                                "settings" settings "settings_sha256" s-sha
                                "schema_sha256" (schema-sha "allure-lifecycle-result.schema.json") "shards" 2)
                "blind" (assoc agent-base "model" "anthropic/blind-test"
                               "instruction_sha256" (instr-sha "blind-agent-instruction.md")
                               "settings" settings "settings_sha256" s-sha)
                "panel" {"image" image "image_sha256" i-sha
                         "plan_file" "booking-core.panel.json"
                         "plan_sha256" (instr-sha "booking-core.panel.json")}}]
    {:controller controller :source source :scratch scratch
     :schemas-dir schemas-dir :instructions-dir instructions-dir :config config}))

(defn with-live-fixture [repo f]
  (with-temp-dir #(f (make-pinned-live-fixture! % repo))))

(defn oci-base-spec [hex40 hex64]
  {:base-image (str "node@sha256:" hex64) :user "node" :port 8901
   :source-url "https://github.com/ragavsathish/loyly" :source-commit hex40
   :cycle "02" :slice "01-booking-core" :score "11/11" :panel-outcome "not-ready"
   :candidate-sha256 hex64 :checklist-sha256 hex64 :scores-sha256 hex64})
