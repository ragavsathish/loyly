defmodule LoylyOracle.InvariantsTest do
  use ExUnit.Case, async: false
  use ExUnitProperties

  alias LoylyOracle.BookingCore
  alias LoylyOracle.BookingCore.{DressingRoom, StandingSlot}
  alias LoylyOracle.SlotLifecycle
  alias LoylyOracle.SlotLifecycle.{Occurrence, ScarcityNotice, WaitingQueueEntry}

  setup do
    reset_ets()
    :ok
  end

  defp reset_ets do
    for resource <- [DressingRoom, StandingSlot, Occurrence, WaitingQueueEntry, ScarcityNotice] do
      Ash.DataLayer.Ets.stop(resource)
    end
  end

  defp seed_room(room_id, open_weekdays) do
    DressingRoom
    |> Ash.Changeset.for_create(:create, %{
      room_id: room_id,
      open_weekdays: open_weekdays,
      slot_duration_minutes: 90
    })
    |> Ash.create!(domain: BookingCore)
  end

  defp seed_slot(room_id, weekday, start_time, end_time) do
    StandingSlot
    |> Ash.Changeset.for_create(:create, %{
      room_id: room_id,
      weekday: weekday,
      start_time: start_time,
      end_time: end_time
    })
    |> Ash.create!(domain: BookingCore, authorize?: false)
  end

  describe "Slice 01 — booking-core.allium guarantees" do
    test "closed-day refusal names the room's configured open weekdays" do
      seed_room("room-a", ["wednesday", "saturday"])
      closed_slot = seed_slot("room-a", "monday", "18:00", "19:30")

      assert {:error, %Ash.Error.Invalid{} = err} =
               closed_slot
               |> Ash.Changeset.for_update(:request_standing_slot, %{household: "A1"})
               |> Ash.update(domain: BookingCore, authorize?: false)

      msg = Exception.message(err)
      assert msg =~ "closed on monday"
      assert msg =~ "wednesday"
      assert msg =~ "saturday"
    end

    test "second standing slot requires another free standing slot to remain" do
      seed_room("room-a", ["saturday"])
      s1 = seed_slot("room-a", "saturday", "16:30", "18:00")
      s2 = seed_slot("room-a", "saturday", "18:00", "19:30")

      {:ok, held1} =
        s1
        |> Ash.Changeset.for_update(:request_standing_slot, %{household: "A1"})
        |> Ash.update(domain: BookingCore, authorize?: false)

      assert held1.status == :held
      assert held1.holder == "A1"

      # Only s2 remains free, so A1 cannot take s2 as a second slot when no other free slot remains
      assert {:error, %Ash.Error.Invalid{}} =
               s2
               |> Ash.Changeset.for_update(:request_standing_slot, %{household: "A1"})
               |> Ash.update(domain: BookingCore, authorize?: false)

      # Adding a third free slot allows A1 to take s2 cleanly
      _s3 = seed_slot("room-a", "saturday", "19:30", "21:00")

      assert {:ok, held2} =
               s2
               |> Ash.Changeset.for_update(:request_standing_slot, %{household: "A1"})
               |> Ash.update(domain: BookingCore, authorize?: false)

      assert held2.status == :held
      assert held2.holder == "A1"
    end

    test "policy enforces only the current holder may give up a standing slot and updates derived views" do
      seed_room("room-a", ["saturday"])
      slot = seed_slot("room-a", "saturday", "18:00", "19:30")

      {:ok, held} =
        slot
        |> Ash.Changeset.for_update(:request_standing_slot, %{household: "A1"})
        |> Ash.update(domain: BookingCore, actor: %{household: "A1"})

      loaded_held =
        Ash.load!(held, [:on_posted_list, :heater_active, :invoicing_active],
          domain: BookingCore,
          actor: %{household: "A1"}
        )

      assert loaded_held.on_posted_list == true
      assert loaded_held.heater_active == true
      assert loaded_held.invoicing_active == true

      # Non-holder B2 is forbidden by Ash.Policy.Authorizer
      assert {:error, %Ash.Error.Forbidden{}} =
               held
               |> Ash.Changeset.for_update(:give_up_standing_slot, %{}, actor: %{household: "B2"})
               |> Ash.update(domain: BookingCore, actor: %{household: "B2"})

      # Holder A1 gives up cleanly
      {:ok, freed} =
        held
        |> Ash.Changeset.for_update(:give_up_standing_slot, %{}, actor: %{household: "A1"})
        |> Ash.update(domain: BookingCore, actor: %{household: "A1"})

      loaded_freed =
        Ash.load!(freed, [:on_posted_list, :heater_active, :invoicing_active],
          domain: BookingCore,
          actor: %{household: "A1"}
        )

      assert loaded_freed.status == :free
      assert loaded_freed.holder == nil
      assert loaded_freed.on_posted_list == false
      assert loaded_freed.heater_active == false
      assert loaded_freed.invoicing_active == false
    end

    test "100 concurrent race runs confirm exactly one holder (SingleHolderUnderConcurrency)" do
      seed_room("room-race", ["saturday"])

      for run <- 1..100 do
        slot = seed_slot("room-race", "saturday", "10:#{String.pad_leading("#{run}", 2, "0")}", "11:30")

        results =
          ["A-#{run}", "B-#{run}", "C-#{run}", "D-#{run}"]
          |> Enum.map(fn hh ->
            Task.async(fn ->
              BookingCore.request_standing_slot_atomic(slot.id, hh, %{household: hh})
            end)
          end)
          |> Task.await_many(5_000)

        confirmed = Enum.filter(results, &match?({:ok, _}, &1))
        assert length(confirmed) == 1
      end
    end

    property "random booking/give-up sequences preserve OneHolderPerStandingSlot and DerivedViewsAgreeWithBookings" do
      check all commands <-
                  StreamData.list_of(
                    StreamData.one_of([
                      StreamData.tuple({
                        StreamData.constant(:request),
                        StreamData.integer(0..2),
                        StreamData.member_of(["A1", "B2", "C3"])
                      }),
                      StreamData.tuple({
                        StreamData.constant(:give_up),
                        StreamData.integer(0..2),
                        StreamData.member_of(["A1", "B2", "C3"])
                      })
                    ]),
                    max_length: 25
                  ),
                max_runs: 40 do
        reset_ets()
        seed_room("room-prop", ["saturday"])

        slots = [
          seed_slot("room-prop", "saturday", "16:30", "18:00"),
          seed_slot("room-prop", "saturday", "18:00", "19:30"),
          seed_slot("room-prop", "saturday", "19:30", "21:00")
        ]

        for cmd <- commands do
          case cmd do
            {:request, idx, hh} ->
              slot = Enum.at(slots, idx)
              _ = BookingCore.request_standing_slot_atomic(slot.id, hh, %{household: hh})

            {:give_up, idx, hh} ->
              slot = Enum.at(slots, idx)
              fresh = Ash.get!(StandingSlot, slot.id, domain: BookingCore, actor: %{household: hh})

              _ =
                fresh
                |> Ash.Changeset.for_update(:give_up_standing_slot, %{}, actor: %{household: hh})
                |> Ash.update(domain: BookingCore, actor: %{household: hh})
          end

          all_slots =
            StandingSlot
            |> Ash.read!(domain: BookingCore, authorize?: false)
            |> Ash.load!([:on_posted_list, :heater_active, :invoicing_active],
              domain: BookingCore,
              authorize?: false
            )

          for s <- all_slots do
            # invariant OneHolderPerStandingSlot
            if s.status == :held, do: assert(s.holder != nil), else: assert(s.holder == nil)

            # invariant DerivedViewsAgreeWithBookings
            expected = s.status == :held
            assert s.on_posted_list == expected
            assert s.heater_active == expected
            assert s.invoicing_active == expected
          end
        end
      end
    end
  end

  describe "Slice 02 — slot-lifecycle.allium guarantees" do
    test "FREE vs SALE occurrence billing distinction and immutability once claimed" do
      occ_free =
        Occurrence
        |> Ash.Changeset.for_create(:create, %{slot_id: "s1", date: "2026-12-19", holder: "A1"})
        |> Ash.create!(domain: SlotLifecycle, authorize?: false)

      occ_sale =
        Occurrence
        |> Ash.Changeset.for_create(:create, %{slot_id: "s2", date: "2026-12-19", holder: "A1"})
        |> Ash.create!(domain: SlotLifecycle, authorize?: false)

      # Non-holder cannot release
      assert {:error, %Ash.Error.Forbidden{}} =
               occ_free
               |> Ash.Changeset.for_update(:release_occurrence, %{mode: :free_offer},
                 actor: %{household: "B2"}
               )
               |> Ash.update(domain: SlotLifecycle, actor: %{household: "B2"})

      {:ok, rel_free} =
        occ_free
        |> Ash.Changeset.for_update(:release_occurrence, %{mode: :free_offer},
          actor: %{household: "A1"}
        )
        |> Ash.update(domain: SlotLifecycle, actor: %{household: "A1"})

      {:ok, rel_sale} =
        occ_sale
        |> Ash.Changeset.for_update(
          :release_occurrence,
          %{mode: :sale_offer, price_ref: "EUR-5.00"},
          actor: %{household: "A1"}
        )
        |> Ash.update(domain: SlotLifecycle, actor: %{household: "A1"})

      {:ok, taken_free} =
        rel_free
        |> Ash.Changeset.for_update(:claim_released_occurrence, %{claimer: "B2"})
        |> Ash.update(domain: SlotLifecycle, actor: %{household: "B2"})

      {:ok, taken_sale} =
        rel_sale
        |> Ash.Changeset.for_update(:claim_released_occurrence, %{claimer: "C3"})
        |> Ash.update(domain: SlotLifecycle, actor: %{household: "C3"})

      taken_free = Ash.load!(taken_free, [:resale_charge_raised], domain: SlotLifecycle, authorize?: false)
      taken_sale = Ash.load!(taken_sale, [:resale_charge_raised], domain: SlotLifecycle, authorize?: false)

      assert taken_free.resale_charge_raised == false
      assert taken_sale.resale_charge_raised == true
      assert taken_sale.price_ref == "EUR-5.00"

      # Claimed occurrence refuses both second claim and holder withdrawal
      assert {:error, _} =
               taken_free
               |> Ash.Changeset.for_update(:claim_released_occurrence, %{claimer: "D4"})
               |> Ash.update(domain: SlotLifecycle, actor: %{household: "D4"})

      assert {:error, _} =
               taken_free
               |> Ash.Changeset.for_update(:withdraw_occurrence_release, %{},
                 actor: %{household: "A1"}
               )
               |> Ash.update(domain: SlotLifecycle, actor: %{household: "A1"})
    end

    test "100 concurrent occurrence claims confirm exactly one taker (SingleTakerUnderConcurrency)" do
      for run <- 1..100 do
        occ =
          Occurrence
          |> Ash.Changeset.for_create(:create, %{
            slot_id: "race-#{run}",
            date: "2026-12-26",
            holder: "A1"
          })
          |> Ash.create!(domain: SlotLifecycle, authorize?: false)

        {:ok, released} =
          occ
          |> Ash.Changeset.for_update(:release_occurrence, %{mode: :free_offer},
            actor: %{household: "A1"}
          )
          |> Ash.update(domain: SlotLifecycle, actor: %{household: "A1"})

        results =
          ["B2", "C3", "D4", "E5"]
          |> Enum.map(fn hh ->
            Task.async(fn ->
              SlotLifecycle.claim_released_occurrence_atomic(released.id, hh, %{household: hh})
            end)
          end)
          |> Task.await_many(5_000)

        confirmed = Enum.filter(results, &match?({:ok, _}, &1))
        assert length(confirmed) == 1
      end
    end

    test "scarcity notice clocks, chooser handoff, decline fallback, and NoOrphanedNoticeSlots" do
      q1 =
        WaitingQueueEntry
        |> Ash.Changeset.for_create(:join_waiting_queue, %{
          household: "Q1",
          enqueued_at: "2026-12-01T10:00:00Z",
          position: 1
        })
        |> Ash.create!(domain: SlotLifecycle)

      # Duplicate active waiting entry is refused
      assert {:error, %Ash.Error.Invalid{}} =
               WaitingQueueEntry
               |> Ash.Changeset.for_create(:join_waiting_queue, %{
                 household: "Q1",
                 enqueued_at: "2026-12-01T10:01:00Z",
                 position: 2
               })
               |> Ash.create(domain: SlotLifecycle)

      q2 =
        WaitingQueueEntry
        |> Ash.Changeset.for_create(:join_waiting_queue, %{
          household: "Q2",
          enqueued_at: "2026-12-01T10:02:00Z",
          position: 2
        })
        |> Ash.create!(domain: SlotLifecycle)

      {:ok, q1_offered} =
        q1
        |> Ash.Changeset.for_update(:offer_slot, %{})
        |> Ash.update(domain: SlotLifecycle)

      notice =
        ScarcityNotice
        |> Ash.Changeset.for_create(:create, %{
          multi_slot_holder: "M1",
          queue_head_id: q1_offered.id
        })
        |> Ash.create!(domain: SlotLifecycle)

      # Before choose clock elapses, queue_head cannot choose
      assert {:error, %Ash.Error.Invalid{}} =
               notice
               |> Ash.Changeset.for_update(:choose_forfeit_slot, %{
                 actor_household: "Q1",
                 slot_id: "slot-2"
               })
               |> Ash.update(domain: SlotLifecycle)

      # Choose clock elapses -> transfers chooser to :queue_head
      {:ok, notice_after_choose_clock} =
        notice
        |> Ash.Changeset.for_update(:elapse_choose_clock, %{})
        |> Ash.update(domain: SlotLifecycle)

      assert notice_after_choose_clock.chooser == :queue_head
      assert notice_after_choose_clock.choose_clock_elapsed == true

      # Queue-head Q1 declines -> advances offer FIFO to Q2
      {:ok, notice_for_q2} =
        notice_after_choose_clock
        |> Ash.Changeset.for_update(:decline_notice_offer, %{})
        |> Ash.update(domain: SlotLifecycle)

      assert notice_for_q2.status == :under_notice
      assert notice_for_q2.queue_head_id == q2.id

      # Q2 chooses forfeit slot -> status :fixed
      {:ok, notice_fixed} =
        notice_for_q2
        |> Ash.Changeset.for_update(:choose_forfeit_slot, %{
          actor_household: "Q2",
          slot_id: "slot-2"
        })
        |> Ash.update(domain: SlotLifecycle)

      assert notice_fixed.status == :fixed
      assert notice_fixed.candidate_slot_id == "slot-2"

      # Notice expiry refuses before Q2 confirms
      assert {:error, %Ash.Error.Invalid{}} =
               notice_fixed
               |> Ash.Changeset.for_update(:elapse_notice_clock, %{})
               |> Ash.update(domain: SlotLifecycle)

      # Q2 declines when no other waiting household remains -> withdraws notice cleanly
      {:ok, notice_withdrawn} =
        notice_fixed
        |> Ash.Changeset.for_update(:decline_notice_offer, %{})
        |> Ash.update(domain: SlotLifecycle)

      assert notice_withdrawn.status == :withdrawn

      # Verify invariant NoOrphanedNoticeSlots
      active_queue =
        WaitingQueueEntry
        |> Ash.read!(domain: SlotLifecycle)
        |> Enum.filter(&(&1.status in [:waiting, :offered]))

      assert active_queue == []
      assert notice_withdrawn.status != :under_notice
    end
  end

  describe "Stack-free evidence export (OpenAPI + OTLP + Mermaid + Allure 3)" do
    test "exports OpenAPI 3.0, W3C OTLP spans, 10 Mermaid charts, neutral JSONL traces, and Allure 3 results" do
      out_dir = Path.join(System.tmp_dir!(), "loyly-ash-evidence-#{System.unique_integer([:positive])}")
      on_exit(fn -> File.rm_rf!(out_dir) end)

      summary = LoylyOracle.EvidenceExporter.export!(out_dir)

      assert summary.span_count > 10
      assert summary.trace_count == 9
      assert length(summary.diagrams) == 10
      assert length(summary.allure_results) == 13

      openapi = summary.openapi |> File.read!() |> Jason.decode!()
      assert openapi["openapi"] =~ ~r/^3\./
      assert Map.has_key?(openapi["paths"], "/standing-slots/{id}/request")
      assert Map.has_key?(openapi["paths"], "/occurrences/{id}/release")
      assert Map.has_key?(openapi["paths"], "/scarcity-notices/{id}/choose")

      otlp = summary.otel_traces |> File.read!() |> Jason.decode!()
      [resource_span] = otlp["resourceSpans"]
      [scope_span] = resource_span["scopeSpans"]
      assert length(scope_span["spans"]) == summary.span_count

      manifest = summary.manifest |> File.read!() |> Jason.decode!()
      assert manifest["schema"] == "loyly.ash-evidence.v1"
      assert length(manifest["files"]) == 26
    end
  end
end
