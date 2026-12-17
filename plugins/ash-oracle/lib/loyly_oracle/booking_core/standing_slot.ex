defmodule LoylyOracle.BookingCore.StandingSlot do
  @moduledoc """
  Pure-Ash ETS resource for Allium entity `StandingSlot` and derived views
  (`DerivedPostedSlotList`, `DerivedHeaterPeriod`, `DerivedInvoicingSignal`)
  from docs/plan/01-booking-core/allium/booking-core.allium.
  """
  use Ash.Resource,
    domain: LoylyOracle.BookingCore,
    data_layer: Ash.DataLayer.Ets,
    extensions: [AshStateMachine, AshJsonApi.Resource],
    authorizers: [Ash.Policy.Authorizer]

  json_api do
    type "standing_slot"
  end

  ets do
    private? false
  end

  state_machine do
    initial_states [:free]
    default_initial_state :free
    state_attribute :status

    transitions do
      transition :request_standing_slot, from: :free, to: :held
      transition :give_up_standing_slot, from: :held, to: :free
    end
  end

  attributes do
    uuid_primary_key :id

    attribute :room_id, :string do
      allow_nil? false
      public? true
    end

    attribute :weekday, :string do
      allow_nil? false
      public? true
    end

    attribute :start_time, :string do
      allow_nil? false
      public? true
    end

    attribute :end_time, :string do
      allow_nil? false
      public? true
    end

    attribute :holder, :string do
      allow_nil? true
      public? true
    end

    attribute :status, :atom do
      constraints one_of: [:free, :held]
      default :free
      allow_nil? false
      public? true
    end
  end

  identities do
    identity :unique_room_slot, [:room_id, :weekday, :start_time] do
      pre_check_with LoylyOracle.BookingCore
    end
  end

  calculations do
    calculate :on_posted_list, :boolean, expr(status == :held and not is_nil(holder))
    calculate :heater_active, :boolean, expr(status == :held)
    calculate :invoicing_active, :boolean, expr(status == :held and not is_nil(holder))
  end

  policies do
    policy action_type(:read) do
      authorize_if always()
    end

    policy action([:create, :destroy, :request_standing_slot]) do
      authorize_if always()
    end

    policy action(:give_up_standing_slot) do
      authorize_if expr(holder == ^actor(:household))
    end
  end

  actions do
    defaults [:read, :destroy]

    create :create do
      primary? true
      accept [:room_id, :weekday, :start_time, :end_time]
    end

    update :request_standing_slot do
      require_atomic? false
      accept []

      argument :household, :string do
        allow_nil? false
      end

      validate LoylyOracle.BookingCore.Validations.OpenWeekday
      validate LoylyOracle.BookingCore.Validations.SecondSlotRequiresFreeRoom

      change set_attribute(:holder, arg(:household))
      change transition_state(:held)
    end

    update :give_up_standing_slot do
      require_atomic? false
      accept []

      change set_attribute(:holder, nil)
      change transition_state(:free)
    end
  end
end
