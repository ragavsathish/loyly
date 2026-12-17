defmodule LoylyOracle.SlotLifecycle.Changes.AdvanceOrWithdrawOnDecline do
  @moduledoc """
  Maintains Allium invariant `NoOrphanedNoticeSlots` and guarantee
  `DeclinePassesOrWithdrawsCleanly`: when the queue-head declines an offer,
  advances the notice to the next FIFO waiting household or withdraws the
  notice cleanly if the queue is empty.
  """
  use Ash.Resource.Change

  require Ash.Query

  @impl true
  def change(changeset, _opts, _context) do
    queue_head_id = changeset.data.queue_head_id

    next_query =
      LoylyOracle.SlotLifecycle.WaitingQueueEntry
      |> Ash.Query.filter(status == :waiting and id != ^queue_head_id)
      |> Ash.Query.sort(position: :asc)

    case Ash.read(next_query, domain: LoylyOracle.SlotLifecycle) do
      {:ok, [next_entry | _]} ->
        changeset
        |> Ash.Changeset.force_change_attribute(:queue_head_id, next_entry.id)
        |> Ash.Changeset.force_change_attribute(:status, :under_notice)
        |> Ash.Changeset.after_action(fn _cs, record ->
          mark_declined(queue_head_id)
          offer_next(next_entry)
          {:ok, record}
        end)

      {:ok, []} ->
        changeset
        |> Ash.Changeset.force_change_attribute(:status, :withdrawn)
        |> Ash.Changeset.after_action(fn _cs, record ->
          mark_declined(queue_head_id)
          {:ok, record}
        end)

      {:error, reason} ->
        Ash.Changeset.add_error(changeset, field: :queue_head_id, message: inspect(reason))
    end
  end

  defp mark_declined(entry_id) do
    case Ash.get(LoylyOracle.SlotLifecycle.WaitingQueueEntry, entry_id,
           domain: LoylyOracle.SlotLifecycle
         ) do
      {:ok, %{status: :offered} = entry} ->
        entry
        |> Ash.Changeset.for_update(:decline_notice_offer, %{})
        |> Ash.update(domain: LoylyOracle.SlotLifecycle)

      _ ->
        :ok
    end
  end

  defp offer_next(entry) do
    entry
    |> Ash.Changeset.for_update(:offer_slot, %{})
    |> Ash.update(domain: LoylyOracle.SlotLifecycle)
  end
end
