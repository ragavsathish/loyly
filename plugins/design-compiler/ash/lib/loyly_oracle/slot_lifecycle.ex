defmodule LoylyOracle.SlotLifecycle do
  @moduledoc """
  Pure-Ash ETS executable specification domain for Slice 02 (slot-lifecycle).
  Maps 1-to-1 to docs/plan/02-slot-lifecycle/allium/slot-lifecycle.allium.
  """
  use Ash.Domain,
    extensions: [AshJsonApi.Domain]

  json_api do
    routes do
      base_route "/occurrences", LoylyOracle.SlotLifecycle.Occurrence do
        get :read
        index :read
        post :create
        patch :release_occurrence, route: "/:id/release"
        patch :claim_released_occurrence, route: "/:id/claim"
        patch :withdraw_occurrence_release, route: "/:id/withdraw"
      end

      base_route "/waiting-queue", LoylyOracle.SlotLifecycle.WaitingQueueEntry do
        get :read
        index :read
        post :join_waiting_queue
        patch :offer_slot, route: "/:id/offer"
        patch :confirm_offer, route: "/:id/confirm"
        patch :decline_notice_offer, route: "/:id/decline"
        patch :leave_waiting_queue, route: "/:id/leave"
      end

      base_route "/scarcity-notices", LoylyOracle.SlotLifecycle.ScarcityNotice do
        get :read
        index :read
        post :create
        patch :choose_forfeit_slot, route: "/:id/choose"
        patch :elapse_choose_clock, route: "/:id/elapse-choose-clock"
        patch :elapse_notice_clock, route: "/:id/elapse-notice-clock"
        patch :decline_notice_offer, route: "/:id/decline"
        patch :withdraw_on_empty_queue, route: "/:id/withdraw"
      end
    end
  end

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
