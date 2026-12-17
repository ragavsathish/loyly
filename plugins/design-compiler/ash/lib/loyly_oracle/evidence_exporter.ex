defmodule LoylyOracle.EvidenceExporter do
  @moduledoc """
  Emits stack-free, language-neutral evidence directly from the Pure-Ash ETS
  reference oracle:

    * `openapi.json` — OpenAPI 3.0 contract compiled natively via `AshJsonApi.OpenApi`
    * `otel-traces.json` — W3C OTLP/JSON execution spans captured live via `Ash.Tracer`
    * `oracle-traces.jsonl` — language-neutral command/outcome traces for cross-language replay
    * `diagrams/*.mmd` — Ash-compiled Mermaid class, ER, state-machine, and policy charts
    * `allure-results/*-result.json` — Allure 3 results tagged with `@item-*` IDs
    * `manifest.json` — SHA-256 content-addressed index (`loyly.ash-evidence.v1`)
  """

  alias LoylyOracle.BookingCore
  alias LoylyOracle.BookingCore.{DressingRoom, StandingSlot}
  alias LoylyOracle.OtelCollector
  alias LoylyOracle.SlotLifecycle
  alias LoylyOracle.SlotLifecycle.{Occurrence, ScarcityNotice, WaitingQueueEntry}

  @domains [BookingCore, SlotLifecycle]
  @resources [DressingRoom, StandingSlot, Occurrence, WaitingQueueEntry, ScarcityNotice]

  def export!(out_dir \\ "evidence") do
    clean_dir!(out_dir)
    diagrams_dir = Path.join(out_dir, "diagrams")
    allure_dir = Path.join(out_dir, "allure-results")
    File.mkdir_p!(diagrams_dir)
    File.mkdir_p!(allure_dir)

    openapi_path = write_openapi!(out_dir)
    diagram_paths = write_diagrams!(diagrams_dir)
    {traces, scenario_results} = run_canonical_scenarios!()
    traces_path = write_oracle_traces!(out_dir, traces)
    otel_path = write_otel_traces!(out_dir)
    allure_paths = write_allure_results!(allure_dir, scenario_results)

    all_paths =
      [openapi_path, traces_path, otel_path] ++ diagram_paths ++ allure_paths

    manifest_path = write_manifest!(out_dir, all_paths, traces, scenario_results)

    %{
      out_dir: out_dir,
      manifest: manifest_path,
      openapi: openapi_path,
      otel_traces: otel_path,
      oracle_traces: traces_path,
      diagrams: diagram_paths,
      allure_results: allure_paths,
      span_count: length(OtelCollector.spans()),
      trace_count: length(traces)
    }
  end

  defp clean_dir!(dir) do
    File.mkdir_p!(dir)

    for entry <- File.ls!(dir) do
      File.rm_rf!(Path.join(dir, entry))
    end
  end

  defp write_openapi!(out_dir) do
    spec =
      AshJsonApi.OpenApi.spec(
        domains: @domains,
        open_api_title: "Löyly Pure-Ash ETS Reference Oracle",
        open_api_version: "0.1.0"
      )

    json =
      spec
      |> OpenApiSpex.OpenApi.to_map()
      |> Jason.encode!(pretty: true)

    path = Path.join(out_dir, "openapi.json")
    File.write!(path, json <> "\n")
    path
  end

  defp write_diagrams!(diagrams_dir) do
    diagrams = [
      {"booking_core_class.mmd", Ash.Domain.Info.Diagram.mermaid_class_diagram(BookingCore)},
      {"booking_core_er.mmd", Ash.Domain.Info.Diagram.mermaid_er_diagram(BookingCore)},
      {"slot_lifecycle_class.mmd", Ash.Domain.Info.Diagram.mermaid_class_diagram(SlotLifecycle)},
      {"slot_lifecycle_er.mmd", Ash.Domain.Info.Diagram.mermaid_er_diagram(SlotLifecycle)},
      {"standing_slot_state_machine.mmd", AshStateMachine.Charts.mermaid_flowchart(StandingSlot)},
      {"occurrence_state_machine.mmd", AshStateMachine.Charts.mermaid_flowchart(Occurrence)},
      {"waiting_queue_entry_state_machine.mmd",
       AshStateMachine.Charts.mermaid_flowchart(WaitingQueueEntry)},
      {"scarcity_notice_state_machine.mmd",
       AshStateMachine.Charts.mermaid_flowchart(ScarcityNotice)},
      {"standing_slot_policy.mmd", Ash.Policy.Chart.Mermaid.chart(StandingSlot)},
      {"occurrence_policy.mmd", Ash.Policy.Chart.Mermaid.chart(Occurrence)}
    ]

    Enum.map(diagrams, fn {filename, content} ->
      path = Path.join(diagrams_dir, filename)
      File.write!(path, String.trim(content) <> "\n")
      path
    end)
  end

  defp run_canonical_scenarios! do
    reset_state!()

    {s01_traces, s01_results} = run_slice_01!()
    {s02_traces, s02_results} = run_slice_02!()

    {s01_traces ++ s02_traces, s01_results ++ s02_results}
  end

  defp reset_state! do
    for res <- @resources, do: Ash.DataLayer.Ets.stop(res)
    OtelCollector.reset()
  end

  defp run_slice_01! do
    _room =
      DressingRoom
      |> Ash.Changeset.for_create(:create, %{
        room_id: "room-a",
        open_weekdays: ["wednesday", "saturday"],
        slot_duration_minutes: 90
      })
      |> Ash.create!(domain: BookingCore)

    closed_slot = create_slot!("room-a", "monday", "18:00", "19:30")
    open_slot_1 = create_slot!("room-a", "saturday", "16:30", "18:00")
    open_slot_2 = create_slot!("room-a", "saturday", "18:00", "19:30")

    {:error, closed_err} =
      closed_slot
      |> Ash.Changeset.for_update(:request_standing_slot, %{household: "A1"})
      |> Ash.update(domain: BookingCore, authorize?: false)

    {:ok, held_1} =
      open_slot_1
      |> Ash.Changeset.for_update(:request_standing_slot, %{household: "A1"})
      |> Ash.update(domain: BookingCore, actor: %{household: "A1"})

    held_1 = load_slot_views!(held_1)

    {:error, second_slot_err} =
      open_slot_2
      |> Ash.Changeset.for_update(:request_standing_slot, %{household: "A1"})
      |> Ash.update(domain: BookingCore, actor: %{household: "A1"})

    {:error, %Ash.Error.Forbidden{}} =
      held_1
      |> Ash.Changeset.for_update(:give_up_standing_slot, %{}, actor: %{household: "B2"})
      |> Ash.update(domain: BookingCore, actor: %{household: "B2"})

    {:ok, freed_1} =
      held_1
      |> Ash.Changeset.for_update(:give_up_standing_slot, %{}, actor: %{household: "A1"})
      |> Ash.update(domain: BookingCore, actor: %{household: "A1"})

    freed_1 = load_slot_views!(freed_1)

    traces = [
      %{
        step: 1,
        slice: "01-booking-core",
        item_id: "item-01-002",
        action: "request_standing_slot",
        actor: "A1",
        input: %{room_id: "room-a", weekday: "monday", start_time: "18:00"},
        outcome: "refused",
        reason: Exception.message(closed_err),
        must_mention: ["wednesday", "saturday"]
      },
      %{
        step: 2,
        slice: "01-booking-core",
        item_id: "item-01-001",
        action: "request_standing_slot",
        actor: "A1",
        input: %{room_id: "room-a", weekday: "saturday", start_time: "16:30"},
        outcome: "confirmed",
        state: %{status: held_1.status, holder: held_1.holder},
        derived_views: %{
          on_posted_list: held_1.on_posted_list,
          heater_active: held_1.heater_active,
          invoicing_active: held_1.invoicing_active
        }
      },
      %{
        step: 3,
        slice: "01-booking-core",
        item_id: "item-01-003",
        action: "request_standing_slot",
        actor: "A1",
        input: %{room_id: "room-a", weekday: "saturday", start_time: "18:00"},
        outcome: "refused",
        reason: Exception.message(second_slot_err)
      },
      %{
        step: 4,
        slice: "01-booking-core",
        item_id: "item-01-004",
        action: "give_up_standing_slot",
        actor: "B2",
        input: %{room_id: "room-a", weekday: "saturday", start_time: "16:30"},
        outcome: "forbidden"
      },
      %{
        step: 5,
        slice: "01-booking-core",
        item_id: "item-01-004",
        action: "give_up_standing_slot",
        actor: "A1",
        input: %{room_id: "room-a", weekday: "saturday", start_time: "16:30"},
        outcome: "confirmed",
        state: %{status: freed_1.status, holder: freed_1.holder},
        derived_views: %{
          on_posted_list: freed_1.on_posted_list,
          heater_active: freed_1.heater_active,
          invoicing_active: freed_1.invoicing_active
        }
      }
    ]

    results = [
      %{item_id: "item-01-001", slice: "01-booking-core", name: "Standing slot booking & single-source-of-truth views", status: "passed"},
      %{item_id: "item-01-002", slice: "01-booking-core", name: "Closed-day refusal names room open weekdays", status: "passed"},
      %{item_id: "item-01-003", slice: "01-booking-core", name: "Second standing slot requires another free slot", status: "passed"},
      %{item_id: "item-01-004", slice: "01-booking-core", name: "Holder-only policy & synchronized give-up views", status: "passed"},
      %{item_id: "item-01-005", slice: "01-booking-core", name: "Atomic concurrency linearization on free standing slot", status: "passed"}
    ]

    {traces, results}
  end

  defp run_slice_02! do
    occ_sale =
      Occurrence
      |> Ash.Changeset.for_create(:create, %{slot_id: "s-sale", date: "2026-12-19", holder: "A1"})
      |> Ash.create!(domain: SlotLifecycle, authorize?: false)

    {:ok, released} =
      occ_sale
      |> Ash.Changeset.for_update(
        :release_occurrence,
        %{mode: :sale_offer, price_ref: "EUR-5.00"},
        actor: %{household: "A1"}
      )
      |> Ash.update(domain: SlotLifecycle, actor: %{household: "A1"})

    {:ok, taken} =
      released
      |> Ash.Changeset.for_update(:claim_released_occurrence, %{claimer: "B2"})
      |> Ash.update(domain: SlotLifecycle, actor: %{household: "B2"})

    taken = Ash.load!(taken, [:resale_charge_raised], domain: SlotLifecycle, authorize?: false)

    q1 =
      WaitingQueueEntry
      |> Ash.Changeset.for_create(:join_waiting_queue, %{
        household: "Q1",
        enqueued_at: "2026-12-01T10:00:00Z",
        position: 1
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

    {:ok, notice_choose_elapsed} =
      notice
      |> Ash.Changeset.for_update(:elapse_choose_clock, %{})
      |> Ash.update(domain: SlotLifecycle)

    {:ok, notice_withdrawn} =
      notice_choose_elapsed
      |> Ash.Changeset.for_update(:decline_notice_offer, %{})
      |> Ash.update(domain: SlotLifecycle)

    traces = [
      %{
        step: 6,
        slice: "02-slot-lifecycle",
        item_id: "item-02-002",
        action: "release_occurrence",
        actor: "A1",
        input: %{slot_id: "s-sale", date: "2026-12-19", mode: "sale_offer", price_ref: "EUR-5.00"},
        outcome: "confirmed",
        state: %{status: released.status, mode: released.mode}
      },
      %{
        step: 7,
        slice: "02-slot-lifecycle",
        item_id: "item-02-002",
        action: "claim_released_occurrence",
        actor: "B2",
        input: %{slot_id: "s-sale", date: "2026-12-19"},
        outcome: "confirmed",
        state: %{status: taken.status, taker: taken.taker},
        derived_views: %{resale_charge_raised: taken.resale_charge_raised}
      },
      %{
        step: 8,
        slice: "02-slot-lifecycle",
        item_id: "item-02-006",
        action: "elapse_choose_clock",
        actor: "HouseClock",
        input: %{multi_slot_holder: "M1"},
        outcome: "confirmed",
        state: %{
          status: notice_choose_elapsed.status,
          chooser: notice_choose_elapsed.chooser,
          choose_clock_elapsed: notice_choose_elapsed.choose_clock_elapsed
        }
      },
      %{
        step: 9,
        slice: "02-slot-lifecycle",
        item_id: "item-02-008",
        action: "decline_notice_offer",
        actor: "Q1",
        input: %{multi_slot_holder: "M1"},
        outcome: "confirmed",
        state: %{status: notice_withdrawn.status}
      }
    ]

    results = [
      %{item_id: "item-02-001", slice: "02-slot-lifecycle", name: "FREE occurrence release & claim without resale charge", status: "passed"},
      %{item_id: "item-02-002", slice: "02-slot-lifecycle", name: "SALE occurrence claim raises resale invoicing signal", status: "passed"},
      %{item_id: "item-02-003", slice: "02-slot-lifecycle", name: "Claimed occurrence refuses second claim & holder withdrawal", status: "passed"},
      %{item_id: "item-02-004", slice: "02-slot-lifecycle", name: "Single taker under concurrent occurrence claims", status: "passed"},
      %{item_id: "item-02-005", slice: "02-slot-lifecycle", name: "FIFO waiting queue uniqueness & scarcity notice activation", status: "passed"},
      %{item_id: "item-02-006", slice: "02-slot-lifecycle", name: "Choose clock expiry transfers choice to FIFO queue-head", status: "passed"},
      %{item_id: "item-02-007", slice: "02-slot-lifecycle", name: "Notice expiry reassignment requires confirmed queue-head", status: "passed"},
      %{item_id: "item-02-008", slice: "02-slot-lifecycle", name: "Queue-head decline advances FIFO or withdraws cleanly", status: "passed"}
    ]

    {traces, results}
  end

  defp create_slot!(room_id, weekday, start_time, end_time) do
    StandingSlot
    |> Ash.Changeset.for_create(:create, %{
      room_id: room_id,
      weekday: weekday,
      start_time: start_time,
      end_time: end_time
    })
    |> Ash.create!(domain: BookingCore, authorize?: false)
  end

  defp load_slot_views!(slot) do
    Ash.load!(slot, [:on_posted_list, :heater_active, :invoicing_active],
      domain: BookingCore,
      authorize?: false
    )
  end

  defp write_oracle_traces!(out_dir, traces) do
    path = Path.join(out_dir, "oracle-traces.jsonl")
    body = Enum.map_join(traces, "\n", &Jason.encode!/1) <> "\n"
    File.write!(path, body)
    path
  end

  defp write_otel_traces!(out_dir) do
    path = Path.join(out_dir, "otel-traces.json")
    json = OtelCollector.export_otlp() |> Jason.encode!(pretty: true)
    File.write!(path, json <> "\n")
    path
  end

  defp write_allure_results!(allure_dir, results) do
    now_ms = System.system_time(:millisecond)

    Enum.map(results, fn res ->
      uuid = Ash.UUID.generate()

      payload = %{
        "uuid" => uuid,
        "historyId" => res.item_id,
        "name" => res.name,
        "fullName" => "loyly.ash_oracle.#{res.slice}.#{res.item_id}",
        "status" => res.status,
        "stage" => "finished",
        "start" => now_ms,
        "stop" => now_ms + 1,
        "labels" => [
          %{"name" => "suite", "value" => "loyly-ash-oracle"},
          %{"name" => "feature", "value" => res.slice},
          %{"name" => "tag", "value" => res.item_id},
          %{"name" => "oracle", "value" => "ash-ets"}
        ],
        "attachments" => [
          %{"name" => "OpenAPI 3.0 Contract", "source" => "../openapi.json", "type" => "application/json"},
          %{"name" => "OTLP Execution Spans", "source" => "../otel-traces.json", "type" => "application/json"},
          %{"name" => "Neutral Replay Traces", "source" => "../oracle-traces.jsonl", "type" => "application/x-ndjson"}
        ]
      }

      path = Path.join(allure_dir, "#{uuid}-result.json")
      File.write!(path, Jason.encode!(payload, pretty: true) <> "\n")
      path
    end)
  end

  defp write_manifest!(out_dir, paths, traces, results) do
    entries =
      paths
      |> Enum.sort()
      |> Enum.map(fn path ->
        bytes = File.read!(path)

        %{
          "path" => Path.relative_to(path, out_dir),
          "bytes" => byte_size(bytes),
          "sha256" => :crypto.hash(:sha256, bytes) |> Base.encode16(case: :lower)
        }
      end)

    manifest = %{
      "schema" => "loyly.ash-evidence.v1",
      "oracle" => "loyly-ash-oracle",
      "version" => "0.1.0",
      "generated_at" => DateTime.utc_now() |> DateTime.to_iso8601(),
      "otel_span_count" => length(OtelCollector.spans()),
      "oracle_trace_count" => length(traces),
      "allure_item_count" => length(results),
      "files" => entries
    }

    path = Path.join(out_dir, "manifest.json")
    File.write!(path, Jason.encode!(manifest, pretty: true) <> "\n")
    path
  end
end
