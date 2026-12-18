defmodule DocsSiteOracle.Publication.SitePage do
  @moduledoc """
  Pure-Ash ETS resource for Allium entity `SitePage`
  (`plugins/docs-site/docs/allium/docs-site.allium`).

  Models an emitted greenfield HTML page belonging to a `SiteBundle`, enforcing
  token-only styling, zero legacy archive paths, and zero broken local links.
  """
  use Ash.Resource,
    domain: DocsSiteOracle.Publication,
    data_layer: Ash.DataLayer.Ets,
    extensions: [AshJsonApi.Resource],
    authorizers: [Ash.Policy.Authorizer]

  json_api do
    type "site_page"
  end

  ets do
    private? false
  end

  attributes do
    uuid_primary_key :id

    attribute :screen_name, :string do
      allow_nil? false
      public? true
    end

    attribute :path, :string do
      allow_nil? false
      public? true
    end

    attribute :heading, :string do
      allow_nil? false
      public? true
    end

    attribute :webmcp_tools, {:array, :string} do
      default []
      allow_nil? false
      public? true
    end

    attribute :tokens_only, :boolean do
      default true
      allow_nil? false
      public? true
    end

    attribute :broken_link_count, :integer do
      default 0
      allow_nil? false
      public? true
    end

    attribute :legacy_artifact, :boolean do
      default false
      allow_nil? false
      public? true
    end
  end

  relationships do
    belongs_to :bundle, DocsSiteOracle.Publication.SiteBundle do
      allow_nil? false
      attribute_writable? true
      public? true
    end
  end

  identities do
    identity :unique_bundle_page_path, [:bundle_id, :path] do
      pre_check_with DocsSiteOracle.Publication
    end
  end

  calculations do
    calculate :links_resolved,
              :boolean,
              expr(broken_link_count == 0 and tokens_only and not legacy_artifact)
  end

  policies do
    policy action_type([:read, :create, :destroy]) do
      authorize_if always()
    end
  end

  actions do
    defaults [:read, :destroy]

    create :create do
      primary? true

      accept [
        :bundle_id,
        :screen_name,
        :path,
        :heading,
        :webmcp_tools,
        :tokens_only,
        :broken_link_count,
        :legacy_artifact
      ]

      validate DocsSiteOracle.Publication.Validations.NoLegacyPagePath
    end
  end
end
