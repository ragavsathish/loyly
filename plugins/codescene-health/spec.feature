Feature: CodeScene code health plugin over code-health.json and opt-in Pi tool

  Rule: Post-build code health receipts enforce a configurable floor and workspace path fencing

    @cycle-029
    Scenario: Code health gate receipt enforces minimum file scores and workspace fencing rejects escaping or missing paths
      Given per-file code health measurements for authored candidate files and a configured minimum score floor
      When the code health receipt is evaluated and validated, and workspace path fencing is checked
      Then files at or above the floor pass while any file below the floor fails the receipt and lists the offending path
      And workspace fencing accepts files inside the candidate room while refusing parent traversal escapes and missing files
