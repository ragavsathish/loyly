defmodule DocsSiteOracle.OtelCollector do
  @moduledoc """
  In-memory W3C OTLP/JSON span collector backing `DocsSiteOracle.OtelTracer`.
  Zero external collector daemon required; exports standards-compliant OTLP/JSON
  for differential grading and OCI 1.1 evidence packaging.
  """
  use Agent

  def start_link(_opts) do
    Agent.start_link(fn -> [] end, name: __MODULE__)
  end

  def record_span(span) when is_map(span) do
    if Process.whereis(__MODULE__) do
      Agent.update(__MODULE__, &[span | &1])
    end

    :ok
  end

  def reset do
    if Process.whereis(__MODULE__) do
      Agent.update(__MODULE__, fn _ -> [] end)
    end

    :ok
  end

  def spans do
    if Process.whereis(__MODULE__) do
      Agent.get(__MODULE__, &Enum.reverse/1)
    else
      []
    end
  end

  def export_otlp do
    ash_vsn =
      case Application.spec(:ash, :vsn) do
        nil -> "3.x"
        vsn -> List.to_string(vsn)
      end

    %{
      "resourceSpans" => [
        %{
          "resource" => %{
            "attributes" => [
              %{"key" => "service.name", "value" => %{"stringValue" => "docs-site-ash-oracle"}},
              %{"key" => "service.version", "value" => %{"stringValue" => "0.1.0"}},
              %{"key" => "loyly.evidence.kind", "value" => %{"stringValue" => "ash-ets-oracle"}},
              %{"key" => "loyly.plugin", "value" => %{"stringValue" => "docs-site"}}
            ]
          },
          "scopeSpans" => [
            %{
              "scope" => %{
                "name" => "ash.tracer",
                "version" => ash_vsn
              },
              "spans" => spans()
            }
          ]
        }
      ]
    }
  end
end
