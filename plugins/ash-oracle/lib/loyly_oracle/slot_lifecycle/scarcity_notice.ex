defmodule LoylyOracle.SlotLifecycle.ScarcityNotice do
  @moduledoc """
  Pure-Ash ETS resource for Allium entity `ScarcityNotice` (slot-lifecycle.allium).
  Models nested choose/notice clocks, queue-head decline fallback, and notice
  withdrawal on an emptied queue.
  """
  use Ash.Resource,
    domain: LoylyOracle.SlotLifecycle,
    data_layer: Ash.DataLayer.Ets,
    extensions: [AshStateMachine, AshJsonApi.Resource]

  json_api do
    type "scarcity_notice"
  end

  ets do
    private? false
  end

  state_machine do
    initial_states [:under_notice]
    default_initial_state :under_notice
    state_attribute :status

    transitions do
      transition :choose_forfeit_slot, from: :under_notice, to: :fixed
      transition :elapse_choose_clock, from: :under_notice, to: :under_notice
      transition :elapse_notice_clock, from: :fixed, to: :reassigned
      transition :decline_notice_offer, from: [:under_notice, :fixed], to: [:under_notice, :withdrawn]
      transition :withdraw_on_empty_queue, from: [:under_notice, :fixed], to: :withdrawn
    end
  end

  attributes do
    uuid_primary_key :id

    attribute :multi_slot_holder, :string do
      allow_nil? false
      public? true
    end

    attribute :candidate_slot_id, :string do
      allow_nil? true
      public? true
    end

    attribute :queue_head_id, :uuid do
      allow_nil? false
      public? true
    end

    attribute :choose_clock_elapsed, :boolean do
      default false
      allow_nil? false
      public? true
    end

    attribute :notice_clock_elapsed, :boolean do
      default false
      allow_nil? false
      public? true
    end

    attribute :chooser, :atom do
      constraints one_of: [:holder, :queue_head]
      default :holder
      allow_nil? false
      public? true
    end

    attribute :status, :atom do
      constraints one_of: [:under_notice, :fixed, :reassigned, :withdrawn]
      default :under_notice
      allow_nil? false
      public? true
    end
  end

  actions do
    defaults [:read, :destroy]

    create :create do
      primary? true
      accept [:multi_slot_holder, :queue_head_id]
    end

    update :choose_forfeit_slot do
      require_atomic? false
      accept []

      argument :actor_household, :string do
        allow_nil? false
      end

      argument :slot_id, :string do
        allow_nil? false
      end

      validate LoylyOracle.SlotLifecycle.Validations.NoticeChooser

      change set_attribute(:candidate_slot_id, arg(:slot_id))
      change transition_state(:fixed)
    end

    update :elapse_choose_clock do
      require_atomic? false
      accept []

      validate absent(:candidate_slot_id)

      change set_attribute(:choose_clock_elapsed, true)
      change set_attribute(:chooser, :queue_head)
      change transition_state(:under_notice)
    end

    update :elapse_notice_clock do
      require_atomic? false
      accept []

      validate LoylyOracle.SlotLifecycle.Validations.ConfirmedQueueHead

      change set_attribute(:notice_clock_elapsed, true)
      change transition_state(:reassigned)
    end

    update :decline_notice_offer do
      require_atomic? false
      accept []

      change LoylyOracle.SlotLifecycle.Changes.AdvanceOrWithdrawOnDecline
    end

    update :withdraw_on_empty_queue do
      require_atomic? false
      accept []

      change transition_state(:withdrawn)
    end
  end
end
