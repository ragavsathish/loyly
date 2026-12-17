defmodule LoylyOracle.Application do
  @moduledoc false
  use Application

  @impl true
  def start(_type, _args) do
    children = [
      LoylyOracle.Serializer,
      LoylyOracle.OtelCollector
    ]

    opts = [strategy: :one_for_one, name: LoylyOracle.Supervisor]
    Supervisor.start_link(children, opts)
  end
end
