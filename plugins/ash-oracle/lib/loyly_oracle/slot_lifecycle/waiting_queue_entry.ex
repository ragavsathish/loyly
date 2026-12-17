defmodule LoylyOracle.SlotLifecycle.WaitingQueueEntry do
  @moduledoc """
  Pure-Ash ETS resource for Allium entity `WaitingQueueEntry` (slot-lifecycle.allium).
  """
  use Ash.Resource,
    domain: LoylyOracle.SlotLifecycle,
    data_layer: Ash.DataLayer.Ets,
    extensions: [AshStateMachine, AshJsonApi.Resource]

  json_api do
    type "waiting_queue_entry"
  end

  ets do
    private? false
  end

  state_machine do
    initial_states [:waiting]
    default_initial_state :waiting
    state_attribute :status

    transitions do
      transition :offer_slot, from: :waiting, to: :offered
      transition :confirm_offer, from: :offered, to: :confirmed
      transition :decline_notice_offer, from: :offered, to: :declined
      transition :leave_waiting_queue, from: [:waiting, :offered], to: :left
    end
  end

  attributes do
    uuid_primary_key :id

    attribute :household, :string do
      allow_nil? false
      public? true
    end

    attribute :enqueued_at, :string do
      allow_nil? false
      public? true
    end

    attribute :position, :integer do
      allow_nil? false
      public? true
    end

    attribute :status, :atom do
      constraints one_of: [:waiting, :offered, :confirmed, :declined, :left]
      default :waiting
      allow_nil? false
      public? true
    end
  end

  actions do
    defaults [:read, :destroy]

    create :join_waiting_queue do
      primary? true
      accept [:household, :enqueued_at, :position]
      validate LoylyOracle.SlotLifecycle.Validations.ActiveQueueUniqueness
    end

    update :offer_slot do
      require_atomic? false
      accept []
      change transition_state(:offered)
    end

    update :confirm_offer do
      require_atomic? false
      accept []
      change transition_state(:confirmed)
    end

    update :decline_notice_offer do
      require_atomic? false
      accept []
      change transition_state(:declined)
    end

    update :leave_waiting_queue do
      require_atomic? false
      accept []
      change transition_state(:left)
    end
  end
end
