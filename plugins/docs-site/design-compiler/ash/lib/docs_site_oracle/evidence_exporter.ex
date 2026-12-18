defmodule DocsSiteOracle.EvidenceExporter do
  @moduledoc """
  Emits stack-free, language-neutral Level 2 evidence directly from the
  docs-site Pure-Ash ETS design compiler:

    * `openapi.json` — OpenAPI 3.0 contract compiled natively via `AshJsonApi.OpenApi`
    * `otel-traces.json` — W3C OTLP/JSON execution spans captured live via `Ash.Tracer`
    * `oracle-traces.jsonl` — language-neutral command/outcome traces for cross-language replay
    * `diagrams/*.mmd` — Ash-compiled Mermaid class, ER, state-machine, and policy charts
    * `allure-results/*-result.json` — Allure 3 results tagged with `@docs-site-001`..`@docs-site-015`
    * `manifest.json` — SHA-256 content-addressed index (`loyly.ash-evidence.v1`)
  """

  alias DocsSiteOracle.Evidence.CanonicalScenarios
  alias DocsSiteOracle.OtelCollector
  alias DocsSiteOracle.Publication
  alias DocsSiteOracle.Publication.{DiagramPlate, OrganismCanvas, SiteBundle, SitePage}

  @domains [Publication]
  @resources [SiteBundle, SitePage, OrganismCanvas, DiagramPlate]

  def export!(out_dir \\ "evidence") do
    clean_dir!(out_dir)
    diagrams_dir = Path.join(out_dir, "diagrams")
    allure_dir = Path.join(out_dir, "allure-results")
    File.mkdir_p!(diagrams_dir)
    File.mkdir_p!(allure_dir)

    openapi_path = write_openapi!(out_dir)
    diagram_paths = write_diagrams!(diagrams_dir)
    {traces, scenario_results} = run_canonical_scenarios!()
    traces_path = write_oracle_traces!(out_dir, traces)
    otel_path = write_otel_traces!(out_dir)
    allure_paths = write_allure_results!(allure_dir, scenario_results)

    all_paths = [openapi_path, traces_path, otel_path] ++ diagram_paths ++ allure_paths
    manifest_path = write_manifest!(out_dir, all_paths, traces, scenario_results)

    %{
      out_dir: out_dir,
      manifest: manifest_path,
      openapi: openapi_path,
      otel_traces: otel_path,
      oracle_traces: traces_path,
      diagrams: diagram_paths,
      allure_results: allure_paths,
      span_count: length(OtelCollector.spans()),
      trace_count: length(traces)
    }
  end

  defp clean_dir!(dir) do
    File.mkdir_p!(dir)

    for entry <- File.ls!(dir) do
      File.rm_rf!(Path.join(dir, entry))
    end
  end

  defp write_openapi!(out_dir) do
    spec =
      AshJsonApi.OpenApi.spec(
        domains: @domains,
        open_api_title: "Löyly Docs-Site Pure-Ash ETS Design Compiler",
        open_api_version: "0.1.0"
      )

    json = spec |> OpenApiSpex.OpenApi.to_map() |> Jason.encode!(pretty: true)
    path = Path.join(out_dir, "openapi.json")
    File.write!(path, json <> "\n")
    path
  end

  defp write_diagrams!(diagrams_dir) do
    diagrams = [
      {"publication_class.mmd", Ash.Domain.Info.Diagram.mermaid_class_diagram(Publication)},
      {"publication_er.mmd", Ash.Domain.Info.Diagram.mermaid_er_diagram(Publication)},
      {"site_bundle_state_machine.mmd", AshStateMachine.Charts.mermaid_flowchart(SiteBundle)},
      {"organism_canvas_state_machine.mmd", AshStateMachine.Charts.mermaid_flowchart(OrganismCanvas)},
      {"diagram_plate_state_machine.mmd", AshStateMachine.Charts.mermaid_flowchart(DiagramPlate)},
      {"site_bundle_policy.mmd", Ash.Policy.Chart.Mermaid.chart(SiteBundle)},
      {"organism_canvas_policy.mmd", Ash.Policy.Chart.Mermaid.chart(OrganismCanvas)},
      {"diagram_plate_policy.mmd", Ash.Policy.Chart.Mermaid.chart(DiagramPlate)}
    ]

    Enum.map(diagrams, fn {filename, content} ->
      path = Path.join(diagrams_dir, filename)
      File.write!(path, String.trim(content) <> "\n")
      path
    end)
  end

  defp run_canonical_scenarios! do
    reset_state!()
    CanonicalScenarios.run_all!()
  end

  defp reset_state! do
    for res <- @resources, do: Ash.DataLayer.Ets.stop(res)
    OtelCollector.reset()
  end

  defp write_oracle_traces!(out_dir, traces) do
    path = Path.join(out_dir, "oracle-traces.jsonl")
    body = Enum.map_join(traces, "\n", &Jason.encode!/1) <> "\n"
    File.write!(path, body)
    path
  end

  defp write_otel_traces!(out_dir) do
    path = Path.join(out_dir, "otel-traces.json")
    json = OtelCollector.export_otlp() |> Jason.encode!(pretty: true)
    File.write!(path, json <> "\n")
    path
  end

  defp write_allure_results!(allure_dir, results) do
    now_ms = System.system_time(:millisecond)
    Enum.map(results, &write_single_allure_result!(allure_dir, &1, now_ms))
  end

  defp write_single_allure_result!(allure_dir, res, now_ms) do
    uuid = Ash.UUID.generate()
    payload = allure_payload(uuid, res, now_ms)
    path = Path.join(allure_dir, "#{uuid}-result.json")
    File.write!(path, Jason.encode!(payload, pretty: true) <> "\n")
    path
  end

  defp allure_payload(uuid, res, now_ms) do
    %{
      "uuid" => uuid,
      "historyId" => res.item_id,
      "name" => res.name,
      "fullName" => "loyly.docs_site_oracle.#{res.item_id}",
      "status" => res.status,
      "stage" => "finished",
      "start" => now_ms,
      "stop" => now_ms + 1,
      "labels" => [
        %{"name" => "suite", "value" => "docs-site-ash-oracle"},
        %{"name" => "feature", "value" => "docs-site"},
        %{"name" => "tag", "value" => res.item_id},
        %{"name" => "oracle", "value" => "ash-ets"}
      ],
      "attachments" => [
        %{"name" => "OpenAPI 3.0 Contract", "source" => "../openapi.json", "type" => "application/json"},
        %{"name" => "OTLP Execution Spans", "source" => "../otel-traces.json", "type" => "application/json"},
        %{"name" => "Neutral Replay Traces", "source" => "../oracle-traces.jsonl", "type" => "application/x-ndjson"}
      ]
    }
  end

  defp write_manifest!(out_dir, paths, traces, results) do
    entries = Enum.map(Enum.sort(paths), &digest_entry(out_dir, &1))

    manifest = %{
      "schema" => "loyly.ash-evidence.v1",
      "oracle" => "docs-site-ash-oracle",
      "version" => "0.1.0",
      "generated_at" => DateTime.utc_now() |> DateTime.to_iso8601(),
      "otel_span_count" => length(OtelCollector.spans()),
      "oracle_trace_count" => length(traces),
      "allure_item_count" => length(results),
      "files" => entries
    }

    path = Path.join(out_dir, "manifest.json")
    File.write!(path, Jason.encode!(manifest, pretty: true) <> "\n")
    path
  end

  defp digest_entry(out_dir, path) do
    bytes = File.read!(path)

    %{
      "path" => Path.relative_to(path, out_dir),
      "bytes" => byte_size(bytes),
      "sha256" => :crypto.hash(:sha256, bytes) |> Base.encode16(case: :lower)
    }
  end
end
