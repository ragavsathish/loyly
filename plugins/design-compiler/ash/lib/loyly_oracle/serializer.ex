defmodule LoylyOracle.Serializer do
  @moduledoc """
  BEAM GenServer serializing concurrent booking/occurrence claims against
  Ash.DataLayer.Ets so overlapping requests are linearized atomically
  (matching Allium guarantees SingleHolderUnderConcurrency and
  SingleTakerUnderConcurrency).
  """
  use GenServer

  def start_link(_opts) do
    GenServer.start_link(__MODULE__, :ok, name: __MODULE__)
  end

  @spec run((-> result)) :: result when result: term()
  def run(fun) when is_function(fun, 0) do
    GenServer.call(__MODULE__, {:run, fun}, 10_000)
  end

  @impl true
  def init(:ok), do: {:ok, %{}}

  @impl true
  def handle_call({:run, fun}, _from, state) do
    {:reply, fun.(), state}
  end
end
