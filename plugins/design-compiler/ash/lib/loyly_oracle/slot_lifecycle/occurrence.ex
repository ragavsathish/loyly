defmodule LoylyOracle.SlotLifecycle.Occurrence do
  @moduledoc """
  Pure-Ash ETS resource for Allium entity `Occurrence` (slot-lifecycle.allium).
  """
  use Ash.Resource,
    domain: LoylyOracle.SlotLifecycle,
    data_layer: Ash.DataLayer.Ets,
    extensions: [AshStateMachine, AshJsonApi.Resource],
    authorizers: [Ash.Policy.Authorizer]

  json_api do
    type "occurrence"
  end

  ets do
    private? false
  end

  state_machine do
    initial_states [:scheduled]
    default_initial_state :scheduled
    state_attribute :status

    transitions do
      transition :release_occurrence, from: :scheduled, to: :released
      transition :claim_released_occurrence, from: :released, to: :taken
      transition :withdraw_occurrence_release, from: :released, to: :scheduled
    end
  end

  attributes do
    uuid_primary_key :id

    attribute :slot_id, :string do
      allow_nil? false
      public? true
    end

    attribute :date, :string do
      allow_nil? false
      public? true
    end

    attribute :holder, :string do
      allow_nil? false
      public? true
    end

    attribute :mode, :atom do
      constraints one_of: [:none, :free_offer, :sale_offer]
      default :none
      allow_nil? false
      public? true
    end

    attribute :price_ref, :string do
      allow_nil? true
      public? true
    end

    attribute :taker, :string do
      allow_nil? true
      public? true
    end

    attribute :status, :atom do
      constraints one_of: [:scheduled, :released, :taken]
      default :scheduled
      allow_nil? false
      public? true
    end
  end

  calculations do
    calculate :resale_charge_raised,
              :boolean,
              expr(status == :taken and mode == :sale_offer and not is_nil(taker))
  end

  policies do
    policy action_type(:read) do
      authorize_if always()
    end

    policy action([:create, :destroy, :claim_released_occurrence]) do
      authorize_if always()
    end

    policy action([:release_occurrence, :withdraw_occurrence_release]) do
      authorize_if expr(holder == ^actor(:household))
    end
  end

  actions do
    defaults [:read, :destroy]

    create :create do
      primary? true
      accept [:slot_id, :date, :holder]
    end

    update :release_occurrence do
      require_atomic? false
      accept []

      argument :mode, :atom do
        allow_nil? false
        constraints one_of: [:free_offer, :sale_offer]
      end

      argument :price_ref, :string do
        allow_nil? true
      end

      change set_attribute(:mode, arg(:mode))
      change set_attribute(:price_ref, arg(:price_ref))
      change transition_state(:released)
    end

    update :claim_released_occurrence do
      require_atomic? false
      accept []

      argument :claimer, :string do
        allow_nil? false
      end

      change set_attribute(:taker, arg(:claimer))
      change transition_state(:taken)
    end

    update :withdraw_occurrence_release do
      require_atomic? false
      accept []

      change set_attribute(:mode, :none)
      change set_attribute(:price_ref, nil)
      change transition_state(:scheduled)
    end
  end
end
