defmodule DocsSiteOracle.InvariantsTest do
  use ExUnit.Case, async: false
  use ExUnitProperties

  alias DocsSiteOracle.Publication
  alias DocsSiteOracle.Publication.{DiagramPlate, OrganismCanvas, SiteBundle, SitePage}

  @required_sources [
    "docs/plan/tokens.json",
    "docs/wow/architecture.md",
    "docs/wow/adopt.md",
    "docs/wow/from-prototype.md",
    "harness/spec.feature",
    "plugins/docs-site/docs/affordances.yaml",
    "plugins/docs-site/docs/spec.feature"
  ]

  @seven_pages [
    "index.html",
    "adopt.html",
    "architecture.html",
    "cycles.html",
    "plugins.html",
    "method.html",
    "from-prototype.html"
  ]

  setup do
    reset_ets()
    :ok
  end

  describe "Weismann barrier, cellular turnover, and one-way evolution (OrganismCanvas)" do
    property "Weismann barrier: deflect_reverse_patch NEVER mutates spec_revision or spec_gap_gi" do
      check all initial_rev <- StreamData.integer(1..50),
                initial_gap <- StreamData.float(min: 0.0, max: 1.0),
                patches <- patch_list_gen(),
                max_runs: 50 do
        reset_ets()
        gap = Float.round(initial_gap, 4)
        canvas = seed_canvas(%{active_stage: -1, spec_revision: initial_rev, spec_gap_gi: gap, paused: true})

        final_canvas =
          Enum.reduce(patches, canvas, fn patch_ref, current ->
            assert_deflection_step!(current, patch_ref, initial_rev, gap)
          end)

        assert {final_canvas.spec_revision, final_canvas.spec_gap_gi, final_canvas.deflected_patch_count} ==
                 {initial_rev, gap, length(patches)}
      end
    end

    property "Cellular turnover: regenerate_disposable_cell increments generation by 1 while keeping organism active" do
      check all initial_gen <- StreamData.integer(1..100),
                initial_rev <- StreamData.integer(1..30),
                turnover_count <- StreamData.integer(1..15),
                max_runs: 50 do
        reset_ets()
        canvas = seed_canvas(%{generation: initial_gen, spec_revision: initial_rev, organism_active: true})

        final_canvas =
          Enum.reduce(1..turnover_count, canvas, fn _step, current ->
            assert_turnover_step!(current, initial_rev)
          end)

        assert {final_canvas.generation, final_canvas.organism_active, final_canvas.spec_revision} ==
                 {initial_gen + turnover_count, true, initial_rev}
      end
    end

    property "One-way evolution: evolve_spec_one_way increments spec_revision by 1 and strictly decreases spec_gap_gi" do
      check all initial_rev <- StreamData.integer(1..20),
                initial_gap <- StreamData.float(min: 0.10, max: 1.0),
                reductions <- reduction_list_gen(),
                max_runs: 50 do
        reset_ets()
        canvas = seed_canvas(%{spec_revision: initial_rev, spec_gap_gi: Float.round(initial_gap, 4)})
        Enum.reduce(reductions, canvas, &assert_evolution_step!(&2, Float.round(&1, 4)))
      end
    end

    test "evolve_spec_one_way transitions 0.28 -> 0.19, enforces policy authorization, and rejects non-positive reduction" do
      canvas = seed_canvas(%{spec_gap_gi: 0.28})

      assert {:error, %Ash.Error.Forbidden{}} = evolve_canvas(canvas, 0.09, :anonymous)
      assert {:error, %Ash.Error.Invalid{}} = evolve_canvas(canvas, 0.0, :architect)

      {:ok, evolved} = evolve_canvas(canvas, 0.09, :architect)
      assert {evolved.spec_revision, evolved.spec_gap_gi, evolved.active_stage} == {2, 0.19, 4}
    end

    property "interleaved canvas operations preserve Weismann barrier, monotonic generation, and monotonic spec_revision" do
      check all commands <- interleaved_command_list_gen(), max_runs: 40 do
        reset_ets()
        canvas = seed_canvas(%{active_stage: 0, generation: 1, spec_revision: 1, spec_gap_gi: 0.50})
        Enum.reduce(commands, canvas, &apply_interleaved_command!(&2, &1))
      end
    end
  end

  describe "Bundle publication & missing-source refusal (SiteBundle, SitePage)" do
    test "missing required repo source (harness/spec.feature) refuses build cleanly with zero partial landing page" do
      missing = "harness/spec.feature"
      bundle = seed_bundle("incomplete-bundle", List.delete(@required_sources, missing))

      assert {:error, %Ash.Error.Invalid{} = err} = build_bundle(bundle, @seven_pages)
      assert Exception.message(err) =~ missing

      {:ok, refused} =
        bundle
        |> Ash.Changeset.for_update(:refuse_missing_source, %{missing_source: missing})
        |> Ash.update(domain: Publication)

      assert_missing_source_refusal!(refused, missing)
    end

    test "greenfield build uses git_sha, produces deterministic digest, and rejects legacy archive paths" do
      bundle_a = seed_bundle("det-a", @required_sources)
      bundle_b = seed_bundle("det-b", @required_sources)

      assert {:error, %Ash.Error.Invalid{}} = build_bundle(bundle_a, @seven_pages ++ ["spec-v2.html"])

      {:ok, built_a} = build_bundle(bundle_a, @seven_pages)
      {:ok, built_b} = build_bundle(bundle_b, Enum.reverse(@seven_pages))

      assert_greenfield_build!(built_a, built_b)
      assert_legacy_page_and_verify_policies!(built_a)
    end
  end

  describe "Diagram plate fullscreen inspection (DiagramPlate)" do
    test "refuses empty or nil src and opens & closes cleanly with valid eager src" do
      assert_invalid_plate_refused!("empty-src", "   ")
      assert_invalid_plate_refused!("nil-src", nil)

      plate =
        seed_plate(%{
          plate_id: "system-context",
          title: "System Context",
          src: "diagrams/system-context.svg",
          category: :context,
          eager_loaded: true
        })

      assert_diagram_lightbox_lifecycle!(plate)
    end
  end

  describe "Stack-free Level 2 evidence export (OpenAPI + OTLP + Mermaid + Allure 3)" do
    test "exports OpenAPI 3.0, W3C OTLP spans, 8 Mermaid charts, neutral JSONL traces, and 15 Allure 3 results" do
      out_dir = Path.join(System.tmp_dir!(), "docs-site-ash-evidence-#{System.unique_integer([:positive])}")
      on_exit(fn -> File.rm_rf!(out_dir) end)

      summary = DocsSiteOracle.EvidenceExporter.export!(out_dir)
      assert_exported_summary!(summary)
      assert_exported_openapi!(summary.openapi)
      assert_exported_traces_and_manifest!(summary)
    end
  end

  defp reset_ets do
    for resource <- [SiteBundle, SitePage, OrganismCanvas, DiagramPlate] do
      Ash.DataLayer.Ets.stop(resource)
    end
  end

  defp patch_list_gen do
    StreamData.list_of(
      StreamData.string(:alphanumeric, min_length: 3, max_length: 20),
      min_length: 1,
      max_length: 15
    )
  end

  defp reduction_list_gen do
    StreamData.list_of(StreamData.float(min: 0.01, max: 0.15), min_length: 1, max_length: 12)
  end

  defp interleaved_command_list_gen do
    StreamData.list_of(
      StreamData.one_of([
        StreamData.tuple({StreamData.constant(:deflect), StreamData.string(:alphanumeric, min_length: 2, max_length: 12)}),
        StreamData.constant(:regenerate),
        StreamData.tuple({StreamData.constant(:evolve), StreamData.float(min: 0.01, max: 0.10)})
      ]),
      max_length: 25
    )
  end

  defp seed_canvas(attrs) do
    defaults = %{
      canvas_id: "canvas-#{System.unique_integer([:positive])}",
      active_stage: 0,
      generation: 1,
      spec_revision: 1,
      spec_gap_gi: 0.28,
      organism_active: true,
      paused: false
    }

    OrganismCanvas
    |> Ash.Changeset.for_create(:create, Map.merge(defaults, attrs))
    |> Ash.create!(domain: Publication)
  end

  defp seed_bundle(slug, present_sources) do
    SiteBundle
    |> Ash.Changeset.for_create(:create, %{
      bundle_slug: slug,
      git_sha: "c5bac60",
      core_scenario_count: 54,
      plugin_count: 9,
      cycle_count: 10,
      required_sources: @required_sources,
      present_sources: present_sources
    })
    |> Ash.create!(domain: Publication)
  end

  defp build_bundle(bundle, pages) do
    bundle
    |> Ash.Changeset.for_update(:build_greenfield_bundle, %{
      emitted_pages: pages,
      emitted_file_count: 23
    })
    |> Ash.update(domain: Publication)
  end

  defp seed_plate(attrs) do
    DiagramPlate
    |> Ash.Changeset.for_create(:create, attrs)
    |> Ash.create!(domain: Publication)
  end

  defp evolve_canvas(canvas, reduction, role) do
    canvas
    |> Ash.Changeset.for_update(:evolve_spec_one_way, %{gap_reduction: reduction}, actor: %{role: role})
    |> Ash.update(domain: Publication, actor: %{role: role})
  end

  defp settle!(canvas) do
    {:ok, settled} =
      canvas
      |> Ash.Changeset.for_update(:settle_canvas, %{})
      |> Ash.update(domain: Publication)

    settled
  end

  defp assert_deflection_step!(current, patch_ref, initial_rev, gap) do
    {:ok, deflected} =
      current
      |> Ash.Changeset.for_update(:deflect_reverse_patch, %{patch_ref: patch_ref})
      |> Ash.update(domain: Publication)

    assert {deflected.status, deflected.active_stage, deflected.paused} == {:deflecting, 1, false}
    assert {deflected.spec_revision, deflected.spec_gap_gi, deflected.generation} ==
             {initial_rev, gap, current.generation}
    assert deflected.deflected_patch_count == current.deflected_patch_count + 1

    settled = settle!(deflected)
    assert settled.status == :idle
    settled
  end

  defp assert_turnover_step!(current, initial_rev) do
    {:ok, regen} =
      current
      |> Ash.Changeset.for_update(:regenerate_disposable_cell, %{})
      |> Ash.update(domain: Publication)

    assert {regen.status, regen.active_stage, regen.paused} == {:regenerating, 2, false}
    assert {regen.generation, regen.organism_active, regen.spec_revision} ==
             {current.generation + 1, true, initial_rev}

    settled = settle!(regen)
    assert settled.status == :idle
    settled
  end

  defp assert_evolution_step!(current, reduction) when current.spec_gap_gi > 0.0 do
    {:ok, evolved} = evolve_canvas(current, reduction, :architect)

    assert {evolved.status, evolved.active_stage, evolved.spec_revision} ==
             {:evolving, 4, current.spec_revision + 1}
    assert evolved.spec_gap_gi < current.spec_gap_gi and evolved.spec_gap_gi >= 0.0

    settle!(evolved)
  end

  defp assert_evolution_step!(current, reduction) do
    assert {:error, %Ash.Error.Invalid{}} = evolve_canvas(current, reduction, :architect)
    current
  end

  defp apply_interleaved_command!(current, {:deflect, patch}) do
    {:ok, next} =
      current
      |> Ash.Changeset.for_update(:deflect_reverse_patch, %{patch_ref: patch})
      |> Ash.update(domain: Publication)

    assert {next.spec_revision, next.spec_gap_gi, next.generation} ==
             {current.spec_revision, current.spec_gap_gi, current.generation}
    assert next.active_stage in -1..4
    settle!(next)
  end

  defp apply_interleaved_command!(current, :regenerate) do
    {:ok, next} =
      current
      |> Ash.Changeset.for_update(:regenerate_disposable_cell, %{})
      |> Ash.update(domain: Publication)

    assert {next.generation, next.organism_active, next.spec_revision} ==
             {current.generation + 1, true, current.spec_revision}
    assert next.active_stage in -1..4
    settle!(next)
  end

  defp apply_interleaved_command!(current, {:evolve, raw_reduction}) do
    if current.spec_gap_gi > 0.0 do
      {:ok, next} = evolve_canvas(current, Float.round(raw_reduction, 4), :spec_author)
      assert next.spec_revision == current.spec_revision + 1
      assert next.spec_gap_gi < current.spec_gap_gi and next.active_stage in -1..4
      settle!(next)
    else
      current
    end
  end

  defp assert_missing_source_refusal!(refused, missing) do
    loaded = Ash.load!(refused, [:no_partial_landing_page, :greenfield_clean], domain: Publication)

    assert {loaded.status, loaded.emitted_pages, loaded.emitted_page_count, loaded.emitted_file_count} ==
             {:refused, [], 0, 0}
    assert {loaded.bundle_digest, loaded.no_partial_landing_page, loaded.greenfield_clean} ==
             {nil, true, false}
    assert loaded.refusal_reason =~ missing
  end

  defp assert_greenfield_build!(built_a, built_b) do
    assert {built_a.git_sha, built_a.emitted_page_count, built_a.emitted_file_count} ==
             {"c5bac60", 7, 23}
    assert built_a.bundle_digest == built_b.bundle_digest
  end

  defp assert_legacy_page_and_verify_policies!(built_a) do
    assert {:error, %Ash.Error.Invalid{}} =
             SitePage
             |> Ash.Changeset.for_create(:create, %{
               bundle_id: built_a.id,
               screen_name: "Legacy",
               path: "eval/index.html",
               heading: "Legacy",
               tokens_only: true,
               broken_link_count: 0
             })
             |> Ash.create(domain: Publication)

    assert {:error, %Ash.Error.Forbidden{}} =
             built_a
             |> Ash.Changeset.for_update(:verify_bundle, %{}, actor: %{role: :reader})
             |> Ash.update(domain: Publication, actor: %{role: :reader})

    {:ok, verified} =
      built_a
      |> Ash.Changeset.for_update(:verify_bundle, %{}, actor: %{role: :gate})
      |> Ash.update(domain: Publication, actor: %{role: :gate})

    assert verified.status == :verified
  end

  defp assert_invalid_plate_refused!(plate_id, src) do
    plate = seed_plate(%{plate_id: plate_id, title: plate_id, src: src, eager_loaded: true})

    assert {:error, %Ash.Error.Invalid{}} =
             plate
             |> Ash.Changeset.for_update(:inspect_diagram_fullscreen, %{})
             |> Ash.update(domain: Publication)
  end

  defp assert_diagram_lightbox_lifecycle!(plate) do
    {:ok, inspecting} =
      plate
      |> Ash.Changeset.for_update(:inspect_diagram_fullscreen, %{})
      |> Ash.update(domain: Publication)

    loaded = Ash.load!(inspecting, [:fullscreen_ready], domain: Publication)
    assert {loaded.status, loaded.lightbox_open, loaded.lightbox_src, loaded.fullscreen_ready} ==
             {:inspecting, true, "diagrams/system-context.svg", true}

    assert {:error, _} =
             loaded
             |> Ash.Changeset.for_update(:inspect_diagram_fullscreen, %{})
             |> Ash.update(domain: Publication)

    {:ok, closed} =
      loaded
      |> Ash.Changeset.for_update(:close_diagram_fullscreen, %{})
      |> Ash.update(domain: Publication)

    assert {closed.status, closed.lightbox_open, closed.lightbox_src} == {:closed, false, nil}
  end

  defp assert_exported_summary!(summary) do
    assert summary.span_count > 10
    assert {summary.trace_count, length(summary.diagrams), length(summary.allure_results)} ==
             {10, 8, 15}
  end

  defp assert_exported_openapi!(openapi_path) do
    openapi = openapi_path |> File.read!() |> Jason.decode!()
    expected_paths = [
      "/site-bundles/{id}/build",
      "/site-bundles/{id}/refuse",
      "/organism-canvases/{id}/deflect",
      "/organism-canvases/{id}/regenerate",
      "/organism-canvases/{id}/evolve",
      "/diagram-plates/{id}/inspect"
    ]

    assert openapi["openapi"] =~ ~r/^3\./
    assert Enum.all?(expected_paths, &Map.has_key?(openapi["paths"], &1))
  end

  defp assert_exported_traces_and_manifest!(summary) do
    traces_raw = File.read!(summary.oracle_traces)
    assert traces_raw =~ "harness/spec.feature" and traces_raw =~ "0.19"

    [resource_span] = summary.otel_traces |> File.read!() |> Jason.decode!() |> Map.fetch!("resourceSpans")
    [scope_span] = resource_span["scopeSpans"]
    assert length(scope_span["spans"]) == summary.span_count

    manifest = summary.manifest |> File.read!() |> Jason.decode!()
    assert {manifest["schema"], manifest["allure_item_count"], length(manifest["files"])} ==
             {"loyly.ash-evidence.v1", 15, 26}
  end
end
