defmodule LoylyOracle.BookingCore do
  @moduledoc """
  Pure-Ash ETS executable specification domain for Slice 01 (booking-core).
  Maps 1-to-1 to docs/plan/01-booking-core/allium/booking-core.allium.
  """
  use Ash.Domain,
    extensions: [AshJsonApi.Domain]

  json_api do
    routes do
      base_route "/dressing-rooms", LoylyOracle.BookingCore.DressingRoom do
        get :read
        index :read
        post :create
      end

      base_route "/standing-slots", LoylyOracle.BookingCore.StandingSlot do
        get :read
        index :read
        post :create
        patch :request_standing_slot, route: "/:id/request"
        patch :give_up_standing_slot, route: "/:id/give-up"
      end
    end
  end

  resources do
    resource LoylyOracle.BookingCore.DressingRoom
    resource LoylyOracle.BookingCore.StandingSlot
  end

  @doc """
  Serialized wrapper around :request_standing_slot to mirror atomic booking
  linearization under concurrent requests (SingleHolderUnderConcurrency).
  """
  def request_standing_slot_atomic(slot_id, household, actor \\ %{household: nil, role: :resident}) do
    LoylyOracle.Serializer.run(fn ->
      case Ash.get(LoylyOracle.BookingCore.StandingSlot, slot_id, domain: __MODULE__, actor: actor) do
        {:ok, fresh_slot} ->
          fresh_slot
          |> Ash.Changeset.for_update(:request_standing_slot, %{household: household}, actor: actor)
          |> Ash.update(domain: __MODULE__, actor: actor)

        error ->
          error
      end
    end)
  end
end
