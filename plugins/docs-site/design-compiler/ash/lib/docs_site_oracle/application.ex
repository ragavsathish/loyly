defmodule DocsSiteOracle.Application do
  @moduledoc false
  use Application

  @impl true
  def start(_type, _args) do
    children = [
      DocsSiteOracle.OtelCollector
    ]

    opts = [strategy: :one_for_one, name: DocsSiteOracle.Supervisor]
    Supervisor.start_link(children, opts)
  end
end
