defmodule DocsSiteOracle.Publication do
  @moduledoc """
  Pure-Ash ETS executable specification domain for `plugins/docs-site/`.
  Maps 1-to-1 to `plugins/docs-site/docs/allium/docs-site.allium`.
  """
  use Ash.Domain,
    extensions: [AshJsonApi.Domain]

  json_api do
    routes do
      base_route "/site-bundles", DocsSiteOracle.Publication.SiteBundle do
        get :read
        index :read
        post :create
        patch :build_greenfield_bundle, route: "/:id/build"
        patch :verify_bundle, route: "/:id/verify"
        patch :refuse_missing_source, route: "/:id/refuse"
      end

      base_route "/site-pages", DocsSiteOracle.Publication.SitePage do
        get :read
        index :read
        post :create
      end

      base_route "/organism-canvases", DocsSiteOracle.Publication.OrganismCanvas do
        get :read
        index :read
        post :create
        patch :deflect_reverse_patch, route: "/:id/deflect"
        patch :regenerate_disposable_cell, route: "/:id/regenerate"
        patch :evolve_spec_one_way, route: "/:id/evolve"
        patch :settle_canvas, route: "/:id/settle"
      end

      base_route "/diagram-plates", DocsSiteOracle.Publication.DiagramPlate do
        get :read
        index :read
        post :create
        patch :inspect_diagram_fullscreen, route: "/:id/inspect"
        patch :close_diagram_fullscreen, route: "/:id/close"
      end
    end
  end

  resources do
    resource DocsSiteOracle.Publication.SiteBundle
    resource DocsSiteOracle.Publication.SitePage
    resource DocsSiteOracle.Publication.OrganismCanvas
    resource DocsSiteOracle.Publication.DiagramPlate
  end
end
