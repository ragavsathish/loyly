defmodule DocsSiteOracle.MixProject do
  use Mix.Project

  def project do
    [
      app: :docs_site_oracle,
      version: "0.1.0",
      elixir: "~> 1.18",
      start_permanent: Mix.env() == :prod,
      deps: deps()
    ]
  end

  def application do
    [
      extra_applications: [:logger],
      mod: {DocsSiteOracle.Application, []}
    ]
  end

  defp deps do
    [
      {:ash, "~> 3.4"},
      {:ash_state_machine, "~> 0.2"},
      {:ash_json_api, "~> 1.4"},
      {:open_api_spex, "~> 3.21"},
      {:simple_sat, "~> 0.1"},
      {:stream_data, "~> 1.1"}
    ]
  end
end
