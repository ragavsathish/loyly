defmodule DocsSiteOracle.Publication.OrganismCanvas do
  @moduledoc """
  Pure-Ash ETS resource for Allium entity `OrganismCanvas`
  (`plugins/docs-site/docs/allium/docs-site.allium`).

  Models the interactive biological philosophy canvas lifecycle
  (`idle -> deflecting | regenerating | evolving -> idle`) and proves:
    * Weismann barrier (`deflect_reverse_patch` never mutates `spec_revision` or `spec_gap_gi`)
    * Cellular turnover (`regenerate_disposable_cell` increments `generation` by 1 while keeping organism active)
    * One-way evolution (`evolve_spec_one_way` increments `spec_revision` by 1 and strictly decreases `spec_gap_gi`)
  """
  use Ash.Resource,
    domain: DocsSiteOracle.Publication,
    data_layer: Ash.DataLayer.Ets,
    extensions: [AshStateMachine, AshJsonApi.Resource],
    authorizers: [Ash.Policy.Authorizer]

  json_api do
    type "organism_canvas"
  end

  ets do
    private? false
  end

  state_machine do
    initial_states [:idle]
    default_initial_state :idle
    state_attribute :status

    transitions do
      transition :deflect_reverse_patch, from: :idle, to: :deflecting
      transition :regenerate_disposable_cell, from: [:idle, :evolving], to: :regenerating
      transition :evolve_spec_one_way, from: :idle, to: :evolving
      transition :settle_canvas, from: [:deflecting, :regenerating, :evolving], to: :idle
    end
  end

  attributes do
    uuid_primary_key :id

    attribute :canvas_id, :string do
      allow_nil? false
      public? true
    end

    attribute :active_stage, :integer do
      constraints min: -1, max: 4
      default 0
      allow_nil? false
      public? true
    end

    attribute :organism_active, :boolean do
      default true
      allow_nil? false
      public? true
    end

    attribute :generation, :integer do
      default 1
      allow_nil? false
      public? true
    end

    attribute :spec_revision, :integer do
      default 1
      allow_nil? false
      public? true
    end

    attribute :spec_gap_gi, :float do
      default 0.28
      allow_nil? false
      public? true
    end

    attribute :deflected_patch_count, :integer do
      default 0
      allow_nil? false
      public? true
    end

    attribute :last_deflected_patch, :string do
      allow_nil? true
      public? true
    end

    attribute :reduced_motion, :boolean do
      default false
      allow_nil? false
      public? true
    end

    attribute :paused, :boolean do
      default false
      allow_nil? false
      public? true
    end

    attribute :status, :atom do
      constraints one_of: [:idle, :deflecting, :regenerating, :evolving]
      default :idle
      allow_nil? false
      public? true
    end
  end

  identities do
    identity :unique_canvas_id, [:canvas_id] do
      pre_check_with DocsSiteOracle.Publication
    end
  end

  calculations do
    calculate :weismann_intact,
              :boolean,
              expr(organism_active and spec_revision >= 1 and spec_gap_gi >= 0.0)

    calculate :converged,
              :boolean,
              expr(spec_gap_gi == 0.0)
  end

  policies do
    policy action_type(:read) do
      authorize_if always()
    end

    policy action([:create, :destroy, :deflect_reverse_patch, :regenerate_disposable_cell, :settle_canvas]) do
      authorize_if always()
    end

    policy action(:evolve_spec_one_way) do
      authorize_if expr(^actor(:role) in [:reader, :architect, :spec_author])
    end
  end

  actions do
    defaults [:read, :destroy]

    create :create do
      primary? true

      accept [
        :canvas_id,
        :active_stage,
        :organism_active,
        :generation,
        :spec_revision,
        :spec_gap_gi,
        :reduced_motion,
        :paused
      ]
    end

    update :deflect_reverse_patch do
      require_atomic? false
      accept []

      argument :patch_ref, :string do
        allow_nil? false
      end

      validate DocsSiteOracle.Publication.Validations.NonEmptyPatchRef

      change DocsSiteOracle.Publication.Changes.DeflectReversePatch
      change transition_state(:deflecting)
    end

    update :regenerate_disposable_cell do
      require_atomic? false
      accept []

      change DocsSiteOracle.Publication.Changes.RegenerateDisposableCell
      change transition_state(:regenerating)
    end

    update :evolve_spec_one_way do
      require_atomic? false
      accept []

      argument :gap_reduction, :float do
        allow_nil? false
      end

      validate DocsSiteOracle.Publication.Validations.PositiveGapReduction

      change DocsSiteOracle.Publication.Changes.EvolveSpecOneWay
      change transition_state(:evolving)
    end

    update :settle_canvas do
      require_atomic? false
      accept []

      change transition_state(:idle)
    end
  end
end
