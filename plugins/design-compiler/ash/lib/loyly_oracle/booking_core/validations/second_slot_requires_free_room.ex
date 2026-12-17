defmodule LoylyOracle.BookingCore.Validations.SecondSlotRequiresFreeRoom do
  @moduledoc """
  Enforces Allium rule `RequestStandingSlot`:
    count(StandingSlots where holder = household and status = held) = 0
      or exists other in StandingSlots where other.status = free
  (`@guarantee SecondSlotRequiresFreeRoom`).
  """
  use Ash.Resource.Validation

  require Ash.Query

  @impl true
  def validate(changeset, _opts, _context) do
    household = Ash.Changeset.get_argument(changeset, :household)
    target_id = changeset.data.id

    held_query =
      LoylyOracle.BookingCore.StandingSlot
      |> Ash.Query.filter(holder == ^household and status == :held)

    other_free_query =
      LoylyOracle.BookingCore.StandingSlot
      |> Ash.Query.filter(status == :free and id != ^target_id)

    with {:ok, held_slots} <- Ash.read(held_query, domain: LoylyOracle.BookingCore, authorize?: false),
         {:ok, other_free} <- Ash.read(other_free_query, domain: LoylyOracle.BookingCore, authorize?: false),
         {:ok, rooms} <- Ash.read(LoylyOracle.BookingCore.DressingRoom, domain: LoylyOracle.BookingCore) do
      open_by_room = Map.new(rooms, &{&1.room_id, &1.open_weekdays})

      bookable_free =
        Enum.filter(other_free, fn slot ->
          slot.weekday in Map.get(open_by_room, slot.room_id, [])
        end)

      if Enum.empty?(held_slots) or not Enum.empty?(bookable_free) do
        :ok
      else
        {:error,
         field: :holder,
         message:
           "household #{household} already holds a standing slot and no other free standing slots remain"}
      end
    end
  end
end
