defmodule DocsSiteOracle.Publication.DiagramPlate do
  @moduledoc """
  Pure-Ash ETS resource for Allium entity `DiagramPlate`
  (`plugins/docs-site/docs/allium/docs-site.allium`).

  Models architecture diagram plate fullscreen inspection (`closed -> inspecting -> closed`),
  refusing inspection when `src` is empty or nil.
  """
  use Ash.Resource,
    domain: DocsSiteOracle.Publication,
    data_layer: Ash.DataLayer.Ets,
    extensions: [AshStateMachine, AshJsonApi.Resource],
    authorizers: [Ash.Policy.Authorizer]

  json_api do
    type "diagram_plate"
  end

  ets do
    private? false
  end

  state_machine do
    initial_states [:closed]
    default_initial_state :closed
    state_attribute :status

    transitions do
      transition :inspect_diagram_fullscreen, from: :closed, to: :inspecting
      transition :close_diagram_fullscreen, from: :inspecting, to: :closed
    end
  end

  attributes do
    uuid_primary_key :id

    attribute :plate_id, :string do
      allow_nil? false
      public? true
    end

    attribute :title, :string do
      allow_nil? false
      public? true
    end

    attribute :src, :string do
      allow_nil? true
      public? true
    end

    attribute :category, :atom do
      constraints one_of: [
                    :context,
                    :containers_overview,
                    :containers_technical,
                    :containers_bus,
                    :lifecycle,
                    :architecture
                  ]

      default :architecture
      allow_nil? false
      public? true
    end

    attribute :eager_loaded, :boolean do
      default true
      allow_nil? false
      public? true
    end

    attribute :orientation, :atom do
      constraints one_of: [:landscape, :portrait]
      default :landscape
      allow_nil? false
      public? true
    end

    attribute :lightbox_open, :boolean do
      default false
      allow_nil? false
      public? true
    end

    attribute :lightbox_src, :string do
      allow_nil? true
      public? true
    end

    attribute :status, :atom do
      constraints one_of: [:closed, :inspecting]
      default :closed
      allow_nil? false
      public? true
    end
  end

  relationships do
    belongs_to :bundle, DocsSiteOracle.Publication.SiteBundle do
      allow_nil? true
      attribute_writable? true
      public? true
    end
  end

  identities do
    identity :unique_plate_id, [:plate_id] do
      pre_check_with DocsSiteOracle.Publication
    end
  end

  calculations do
    calculate :fullscreen_ready,
              :boolean,
              expr(
                status == :inspecting and lightbox_open and eager_loaded and not is_nil(lightbox_src) and
                  lightbox_src != ""
              )
  end

  policies do
    policy action_type(:read) do
      authorize_if always()
    end

    policy action([:create, :destroy, :inspect_diagram_fullscreen, :close_diagram_fullscreen]) do
      authorize_if always()
    end
  end

  actions do
    defaults [:read, :destroy]

    create :create do
      primary? true
      accept [:plate_id, :title, :src, :category, :eager_loaded, :orientation, :bundle_id]
    end

    update :inspect_diagram_fullscreen do
      require_atomic? false
      accept []

      validate DocsSiteOracle.Publication.Validations.NonEmptyDiagramSrc

      change DocsSiteOracle.Publication.Changes.OpenDiagramLightbox
      change transition_state(:inspecting)
    end

    update :close_diagram_fullscreen do
      require_atomic? false
      accept []

      change set_attribute(:lightbox_open, false)
      change set_attribute(:lightbox_src, nil)
      change transition_state(:closed)
    end
  end
end
