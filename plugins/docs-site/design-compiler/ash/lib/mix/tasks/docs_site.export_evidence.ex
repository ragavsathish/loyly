defmodule Mix.Tasks.DocsSite.ExportEvidence do
  @moduledoc """
  Exports stack-free evidence artifacts from the docs-site Pure-Ash ETS design compiler:

      mix docs_site.export_evidence [--out DIR]

  Produces:
    * openapi.json           (AshJsonApi.OpenApi OpenAPI 3.0 contract)
    * otel-traces.json       (W3C OTLP/JSON spans via Ash.Tracer)
    * oracle-traces.jsonl    (language-neutral replay traces for cross-language grading)
    * diagrams/*.mmd         (Mermaid class, ER, state-machine, and policy charts)
    * allure-results/*.json  (Allure 3 results tagged with @docs-site-*)
    * manifest.json          (SHA-256 content-addressed evidence index)
  """
  use Mix.Task

  @shortdoc "Export OpenAPI, OTLP traces, Mermaid diagrams, and Allure 3 evidence for docs-site"

  @impl Mix.Task
  def run(args) do
    Mix.Task.run("app.start")

    {opts, _rest, _invalid} = OptionParser.parse(args, strict: [out: :string])
    out_dir = Keyword.get(opts, :out, "evidence")

    summary = DocsSiteOracle.EvidenceExporter.export!(out_dir)

    Mix.shell().info(
      Jason.encode!(
        %{
          ok: true,
          out_dir: summary.out_dir,
          manifest: summary.manifest,
          openapi: summary.openapi,
          otel_traces: summary.otel_traces,
          otel_spans: summary.span_count,
          oracle_traces: summary.trace_count,
          diagrams: length(summary.diagrams),
          allure_results: length(summary.allure_results)
        },
        pretty: true
      )
    )
  end
end
