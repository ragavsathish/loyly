defmodule LoylyOracle.SlotLifecycle do
  @moduledoc """
  Pure-Ash ETS executable specification domain for Slice 02 (slot-lifecycle).
  Maps 1-to-1 to docs/plan/02-slot-lifecycle/allium/slot-lifecycle.allium.
  """
  use Ash.Domain

  resources do
    resource LoylyOracle.SlotLifecycle.Occurrence
    resource LoylyOracle.SlotLifecycle.WaitingQueueEntry
    resource LoylyOracle.SlotLifecycle.ScarcityNotice
  end

  @doc """
  Serialized wrapper around :claim_released_occurrence to guarantee exactly
  one taker under concurrent claims (SingleTakerUnderConcurrency).
  """
  def claim_released_occurrence_atomic(occurrence_id, claimer, actor \\ %{household: nil, role: :resident}) do
    LoylyOracle.Serializer.run(fn ->
      case Ash.get(LoylyOracle.SlotLifecycle.Occurrence, occurrence_id, domain: __MODULE__, actor: actor) do
        {:ok, fresh_occ} ->
          fresh_occ
          |> Ash.Changeset.for_update(:claim_released_occurrence, %{claimer: claimer}, actor: actor)
          |> Ash.update(domain: __MODULE__, actor: actor)

        error ->
          error
      end
    end)
  end
end
