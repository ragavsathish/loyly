(ns loyly.spec-check.cycle-model
  "Executable Gherkin check for @cycle-023 (standalone Module B affordances)."
  (:require [babashka.fs :as fs]
            [loyly.affordances :as aff]
            [loyly.hjson :as hjson]
            [loyly.spec-check.support :as s]))

(defn check-cycle-023 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [tok (s/write-file! (fs/path tmp "tokens.json")
                               (str (hjson/compact-json
                                     {"$schema" "https://www.designtokens.org/schemas/2025.10/format.json"
                                      "color" {"primary" {"$type" "color" "$value" {"hex" "#112233"}}}}) "\n"))
            _ (s/write-file! (fs/path tmp "base.yaml")
                             (str "slice: s1\nversion: 1\naudience:\n  user: person\n"
                                  "actions:\n  ActA:\n    intent: Do A\n    submit: Go\n    audience: [user]\n"
                                  "    input:\n      who: {component: textbox, type: string, label: Who}\n"
                                  "    call: {method: POST, path: /api/a, body: {who: \"{who}\"}}\n"
                                  "    tool: {name: actA}\n"
                                  "screens:\n  Home:\n    path: /\n    offers: [ActA]\n    links: {Next: Sub}\n"
                                  "ui:\n  action: card\n  submit: button\n  outcome: alert\n  refusal: alert\n  link: link\n  tokens: tokens.json\n"
                                  "conformance:\n  - every action is offered\nsteps:\n  \"user does A\": ActA\n"))
            child (s/write-file! (fs/path tmp "child.yaml")
                                 (str "slice: s2\nextends: base.yaml\nversion: 1\n"
                                      "actions:\n  ActB:\n    intent: Do B\n    submit: Go B\n    audience: [user]\n"
                                      "    input:\n      choice: {component: select, type: string, label: Choice}\n"
                                      "    call: {method: POST, path: \"/api/b/{choice}\", body: {choice: \"{choice}\"}}\n"
                                      "    tool: {name: actB}\n"
                                      "screens:\n  Sub:\n    path: /sub\n    reachedFrom: Home\n    offers: [ActB]\n    links: {Back: Home}\n"
                                      "steps:\n  \"user does B\": ActB\n"))
            bnd (s/write-file! (fs/path tmp "binding.yaml")
                               "system: TestDS\nrecognise:\n  card: .c\n  textbox: input\n  select: select\n  button: button\n  alert: .a\n  link: a\n")
            bad-bnd (s/write-file! (fs/path tmp "bad-binding.yaml") "system: BrokenDS\nrecognise:\n  card: .c\n")
            loaded (aff/load-contract child)
            ok-res (aff/validate-contract loaded :tokens-path tok :binding-path bnd)
            call (aff/resolve-action-call loaded "actB" {"choice" "x"})
            bad-b (aff/validate-contract loaded :tokens-path tok :binding-path bad-bnd)
            unreach (aff/validate-contract (assoc-in loaded ["screens" "Orphan"] {"path" "/orphan" "offers" ["ActA"]}))
            dup-tool (aff/validate-contract (assoc-in loaded ["actions" "ActB" "tool" "name"] "actA"))]
        (s/assert-all! [[(true? (:ok ok-res)) "valid composed affordances pass"]
                        [(= 2 (get-in ok-res [:counts :actions])) "composed actions count = 2"]
                        [(= "/api/b/x" (:path call)) "resolved action call path interpolated"]
                        [(= {"choice" "x"} (:body call)) "resolved action call body interpolated"]
                        [(false? (:ok bad-b)) "missing binding selectors refused"]
                        [(false? (:ok unreach)) "unreachable screen refused"]
                        [(false? (:ok dup-tool)) "duplicate tool.name refused"]])))))
