defmodule LoylyOracle.BookingCore.Validations.OpenWeekday do
  @moduledoc """
  Enforces `weekday in room.open_weekdays` from Allium rule `RequestStandingSlot`
  and guarantees closed-day refusals name the room's open weekdays
  (`@guarantee ClosedDayRefusalNamesOpenDays`).
  """
  use Ash.Resource.Validation

  require Ash.Query

  @impl true
  def validate(changeset, _opts, _context) do
    room_id = Ash.Changeset.get_attribute(changeset, :room_id)
    weekday = Ash.Changeset.get_attribute(changeset, :weekday)

    query =
      LoylyOracle.BookingCore.DressingRoom
      |> Ash.Query.filter(room_id == ^room_id)

    case Ash.read_one(query, domain: LoylyOracle.BookingCore) do
      {:ok, nil} ->
        {:error, field: :room_id, message: "dressing room #{room_id} is not configured"}

      {:ok, room} ->
        if weekday in room.open_weekdays do
          :ok
        else
          open_list = Enum.join(room.open_weekdays, ", ")

          {:error,
           field: :weekday,
           message:
             "#{room.room_id} is closed on #{weekday}; open weekdays for #{room.room_id}: #{open_list}"}
        end

      {:error, reason} ->
        {:error, field: :room_id, message: "unable to inspect dressing room: #{inspect(reason)}"}
    end
  end
end
