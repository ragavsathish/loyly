defmodule DocsSiteOracle.OtelTracer do
  @moduledoc """
  Native `Ash.Tracer` implementation emitting W3C OTLP/JSON spans for every
  Ash action, validation, calculation, and SAT-verified policy evaluation.
  """
  @behaviour Ash.Tracer

  @stack_key :docs_site_otel_span_stack
  @ctx_key :docs_site_otel_trace_ctx

  @impl true
  def trace_type?(_type), do: true

  @impl true
  def start_span(type, name) do
    stack = Process.get(@stack_key, [])
    {trace_id, parent_span_id} = resolve_parent(stack)
    span_id = random_hex(8)

    span = %{
      "traceId" => trace_id,
      "spanId" => span_id,
      "parentSpanId" => parent_span_id,
      "name" => format_val(name),
      "kind" => 1,
      "startTimeUnixNano" => Integer.to_string(System.system_time(:nanosecond)),
      "attributes" => [
        otlp_attr("ash.span.type", format_val(type))
      ],
      "status" => %{"code" => 1}
    }

    Process.put(@stack_key, [span | stack])
    :ok
  end

  @impl true
  def stop_span do
    case Process.get(@stack_key, []) do
      [span | rest] ->
        Process.put(@stack_key, rest)

        finished =
          span
          |> Map.put("endTimeUnixNano", Integer.to_string(System.system_time(:nanosecond)))
          |> drop_nil_parent()

        DocsSiteOracle.OtelCollector.record_span(finished)
        :ok

      [] ->
        :ok
    end
  end

  @impl true
  def get_span_context do
    case Process.get(@stack_key, []) do
      [top | _] -> {top["traceId"], top["spanId"]}
      [] -> Process.get(@ctx_key)
    end
  end

  @impl true
  def set_span_context(ctx) do
    Process.put(@ctx_key, ctx)
    :ok
  end

  @impl true
  def set_metadata(_type, metadata) when is_map(metadata) do
    extra =
      metadata
      |> Map.take([:domain, :resource, :resource_short_name, :action, :authorize?])
      |> Enum.reject(fn {_k, v} -> is_nil(v) end)
      |> Enum.map(fn {k, v} -> otlp_attr("ash.#{k}", format_val(v)) end)

    update_top_span(fn span ->
      Map.update(span, "attributes", extra, &(&1 ++ extra))
    end)
  end

  def set_metadata(_type, _metadata), do: :ok

  @impl true
  def set_error(error, _opts \\ []) do
    msg =
      if is_exception(error),
        do: Exception.message(error),
        else: inspect(error)

    update_top_span(fn span ->
      span
      |> Map.put("status", %{"code" => 2, "message" => String.slice(msg, 0, 240)})
      |> Map.update("attributes", [], &(&1 ++ [otlp_attr("error.message", String.slice(msg, 0, 240))]))
    end)
  end

  @impl true
  def set_handled_error(error, opts \\ []), do: set_error(error, opts)

  defp resolve_parent([top | _]), do: {top["traceId"], top["spanId"]}

  defp resolve_parent([]) do
    case Process.get(@ctx_key) do
      {trace_id, parent_id} -> {trace_id, parent_id}
      _ -> {random_hex(16), nil}
    end
  end

  defp update_top_span(fun) do
    case Process.get(@stack_key, []) do
      [top | rest] ->
        Process.put(@stack_key, [fun.(top) | rest])
        :ok

      [] ->
        :ok
    end
  end

  defp drop_nil_parent(%{"parentSpanId" => nil} = span), do: Map.delete(span, "parentSpanId")
  defp drop_nil_parent(span), do: span

  defp otlp_attr(key, val) do
    %{"key" => key, "value" => %{"stringValue" => val}}
  end

  defp format_val(v) when is_atom(v), do: Atom.to_string(v)
  defp format_val(v) when is_binary(v), do: v
  defp format_val(v) when is_list(v), do: Enum.map_join(v, ".", &format_val/1)
  defp format_val(v), do: inspect(v)

  defp random_hex(bytes) do
    bytes |> :crypto.strong_rand_bytes() |> Base.encode16(case: :lower)
  end
end
