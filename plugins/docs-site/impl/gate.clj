#!/usr/bin/env bb
;; Executable 15-scenario publication gate for plugins/docs-site/docs/spec.feature
(ns docs-site.gate
  (:require [babashka.classpath :as cp]
            [babashka.fs :as fs]
            [clojure.string :as str]))

(cp/add-classpath (str (fs/parent *file*)))

(require '[gate-checks.support :as sup]
         '[gate-checks.core :as core]
         '[gate-checks.advanced :as adv])

(defn- assert-gen-ok! [label res]
  (when-not (zero? (:exit res))
    (throw (ex-info (str label " failed: " (str/trim (:err res))) {}))))

(defn- run-step [[tag title f]]
  (try
    (println (format "  ok   %s  %s — %s" tag title (f)))
    {:tag tag :ok true}
    (catch Throwable t
      (println (format "  FAIL %s  %s — %s" tag title (.getMessage t)))
      {:tag tag :ok false})))

(defn- build-steps [{:keys [repo tmp out1 out2 req!]}]
  [["@docs-site-001" "Affordance contract & DTCG tokens valid" #(core/check-001 repo)]
   ["@docs-site-002" "7 greenfield pages emitted with 0 legacy files" #(do (req!) (core/check-002 out1))]
   ["@docs-site-003" "Plugin catalog derived from plugin.json manifests" #(do (req!) (core/check-003 repo out1))]
   ["@docs-site-004" "Core & oracle scenario counts + git SHA derived" #(do (req!) (core/check-004 repo out1))]
   ["@docs-site-005" "Diagrams & standalone guides copied and linked" #(do (req!) (core/check-005 repo out1))]
   ["@docs-site-006" "Zero broken local links across all pages" #(do (req!) (core/check-006 out1))]
   ["@docs-site-007" "Light-first CSS uses only tokens.json colours" #(do (req!) (core/check-007 repo out1))]
   ["@docs-site-008" "WebMCP data-tool & ARIA roles conform" #(do (req!) (core/check-008 out1))]
   ["@docs-site-009" "Deterministic & idempotent SHA-256 digests" #(do (req!) (adv/check-009 out1 out2))]
   ["@docs-site-010" "Missing required source fails loudly, no partial output" #(adv/check-010 repo tmp)]
   ["@docs-site-011" "Oracle cycle replay derived verbatim from harness/cycles" #(do (req!) (adv/check-011 repo out1))]
   ["@docs-site-012" "From-prototype chapter & prototype oracle golden 10/10" #(do (req!) (adv/check-012 repo out1))]
   ["@docs-site-013" "Living-organism biology animation & reduced motion" #(do (req!) (adv/check-013 out1))]
   ["@docs-site-014" "Exact primary nav order & per-page structural contracts" #(do (req!) (adv/check-014 repo out1))]
   ["@docs-site-015" "Responsive breakpoints, eager diagrams, lightbox, dark stage & favicon" #(do (req!) (adv/check-015 out1))]
   ["@docs-site-016" "Optional Allure 3 bundle + artifacts/ copied, agent/ excluded" #(do (req!) (adv/check-016 repo tmp out1))]])

(defn -main [& argv]
  (let [repo (fs/canonicalize (or (:repo (sup/parse-args argv)) "."))
        tmp (fs/create-temp-dir {:prefix "loyly-docs-site-gate-"})
        out1 (fs/path tmp "out-1")
        out2 (fs/path tmp "out-2")]
    (try
      (let [g1 (sup/run-generator repo out1)
            g2 (sup/run-generator repo out2)
            req! #(do (assert-gen-ok! "generator" g1) (assert-gen-ok! "generator run 2" g2))
            results (mapv run-step (build-steps {:repo repo :tmp tmp :out1 out1 :out2 out2 :req! req!}))
            passed (count (filter :ok results))]
        (println (format "\ndocs-site gate: %d/%d passed" passed (count results)))
        (System/exit (if (= passed (count results)) 0 1)))
      (finally (fs/delete-tree tmp)))))

(apply -main *command-line-args*)
