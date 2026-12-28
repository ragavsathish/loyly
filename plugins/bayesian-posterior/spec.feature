Feature: Bayesian posterior plugin over plain scores.json and Allure files

  Rule: Hierarchical Bayesian posterior separates persistent spec gaps from single-cycle noise

    @cycle-024
    Scenario: Bayesian posterior ranks persistent unreached failures above one-off misses, enforces s > f, and isolates oracle truth
      Given a multi-cycle score history containing a persistent unreached item, a single-cycle miss, and carried items
      When the hierarchical Bayesian posterior is fit over those cycles with oracle golden counts
      Then the persistent unreached item is counted as fail under INV-6 and ranks highest in P(spec gap)
      And every grader satisfies sensitivity > false pass with Youden's J > 0
      And instrument truth omega responds to oracle goldens independently of product verdicts

    @cycle-025
    Scenario: Bayesian posterior runs posterior predictive checks, anchors deterministic items and judge goldens, and deduplicates layered tool reporters
      Given a multi-cycle history with optional layered Allure tool results, deterministic item anchors, and judge golden counts
      When the hierarchical Bayesian posterior loads the dataset and fits the model
      Then repeat runs of the same tool collapse to one tool observation and PPC gate passes

    @cycle-026
    Scenario: Bayesian posterior reports HiBayES-grade ESS/split-R-hat diagnostics and verifies small-sample parameter recovery via SBC
      Given a multi-cycle plate geometry of items across C4 components
      When the posterior runs MCMC diagnostics and Simulation-Based Calibration (SBC) with planted spec gaps
      Then ESS/split-R-hat diagnostics emit cleanly and SBC recovers planted spec gaps

    @loyly-cycle-004
    Scenario: Löyly C4 model.json maps all filed cycles into plates and yields a valid posterior
      Given harness/project/loyly/model.json and the filed cycles under harness/cycles
      When the Bayesian posterior loads the C4 plates and fits the recorded cycle history
      Then both 01-booking-core and 02-slot-lifecycle component plates are populated with omega > 0.95
