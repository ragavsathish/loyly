defmodule DocsSiteOracle.Publication.SiteBundle do
  @moduledoc """
  Pure-Ash ETS resource for Allium entity `SiteBundle`
  (`plugins/docs-site/docs/allium/docs-site.allium`).

  Models greenfield multi-page bundle lifecycle (`draft -> built -> verified | refused`),
  enforcing complete repository sources, zero legacy archive files, and zero partial
  landing pages on refusal.
  """
  use Ash.Resource,
    domain: DocsSiteOracle.Publication,
    data_layer: Ash.DataLayer.Ets,
    extensions: [AshStateMachine, AshJsonApi.Resource],
    authorizers: [Ash.Policy.Authorizer]

  json_api do
    type "site_bundle"
  end

  ets do
    private? false
  end

  state_machine do
    initial_states [:draft]
    default_initial_state :draft
    state_attribute :status

    transitions do
      transition :build_greenfield_bundle, from: :draft, to: :built
      transition :verify_bundle, from: :built, to: :verified
      transition :refuse_missing_source, from: [:draft, :built], to: :refused
    end
  end

  attributes do
    uuid_primary_key :id

    attribute :bundle_slug, :string do
      allow_nil? false
      public? true
    end

    attribute :git_sha, :string do
      allow_nil? false
      public? true
    end

    attribute :core_scenario_count, :integer do
      default 0
      allow_nil? false
      public? true
    end

    attribute :plugin_count, :integer do
      default 0
      allow_nil? false
      public? true
    end

    attribute :cycle_count, :integer do
      default 0
      allow_nil? false
      public? true
    end

    attribute :emitted_file_count, :integer do
      default 0
      allow_nil? false
      public? true
    end

    attribute :required_sources, {:array, :string} do
      default []
      allow_nil? false
      public? true
    end

    attribute :present_sources, {:array, :string} do
      default []
      allow_nil? false
      public? true
    end

    attribute :missing_sources, {:array, :string} do
      default []
      allow_nil? false
      public? true
    end

    attribute :emitted_pages, {:array, :string} do
      default []
      allow_nil? false
      public? true
    end

    attribute :emitted_page_count, :integer do
      default 0
      allow_nil? false
      public? true
    end

    attribute :legacy_files_present, :boolean do
      default false
      allow_nil? false
      public? true
    end

    attribute :bundle_digest, :string do
      allow_nil? true
      public? true
    end

    attribute :refusal_reason, :string do
      allow_nil? true
      public? true
    end

    attribute :status, :atom do
      constraints one_of: [:draft, :built, :verified, :refused]
      default :draft
      allow_nil? false
      public? true
    end
  end

  relationships do
    has_many :pages, DocsSiteOracle.Publication.SitePage do
      destination_attribute :bundle_id
      public? true
    end

    has_many :diagram_plates, DocsSiteOracle.Publication.DiagramPlate do
      destination_attribute :bundle_id
      public? true
    end
  end

  identities do
    identity :unique_bundle_slug, [:bundle_slug] do
      pre_check_with DocsSiteOracle.Publication
    end
  end

  calculations do
    calculate :greenfield_clean,
              :boolean,
              expr(status in [:built, :verified] and not legacy_files_present and is_nil(refusal_reason))

    calculate :no_partial_landing_page,
              :boolean,
              expr(status != :refused or (emitted_page_count == 0 and emitted_file_count == 0))

    calculate :all_seven_pages_emitted,
              :boolean,
              expr(emitted_page_count >= 7 and not legacy_files_present)
  end

  policies do
    policy action_type(:read) do
      authorize_if always()
    end

    policy action([:create, :destroy, :build_greenfield_bundle, :refuse_missing_source]) do
      authorize_if always()
    end

    policy action(:verify_bundle) do
      authorize_if expr(^actor(:role) in [:gate, :grader])
    end
  end

  actions do
    defaults [:read, :destroy]

    create :create do
      primary? true

      accept [
        :bundle_slug,
        :git_sha,
        :core_scenario_count,
        :plugin_count,
        :cycle_count,
        :required_sources,
        :present_sources
      ]
    end

    update :build_greenfield_bundle do
      require_atomic? false
      accept []

      argument :emitted_pages, {:array, :string} do
        allow_nil? false
      end

      argument :emitted_file_count, :integer do
        allow_nil? true
      end

      validate DocsSiteOracle.Publication.Validations.AllRequiredSourcesPresent

      change DocsSiteOracle.Publication.Changes.RecordGreenfieldBuild
      change transition_state(:built)
    end

    update :verify_bundle do
      require_atomic? false
      accept []

      change transition_state(:verified)
    end

    update :refuse_missing_source do
      require_atomic? false
      accept []

      argument :missing_source, :string do
        allow_nil? true
      end

      validate DocsSiteOracle.Publication.Validations.MissingSourceDeclared

      change DocsSiteOracle.Publication.Changes.RecordSourceRefusal
      change transition_state(:refused)
    end
  end
end
