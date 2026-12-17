defmodule LoylyOracle.BookingCore.DressingRoom do
  @moduledoc """
  Pure-Ash ETS resource for Allium entity `DressingRoom` (booking-core.allium).
  """
  use Ash.Resource,
    domain: LoylyOracle.BookingCore,
    data_layer: Ash.DataLayer.Ets,
    extensions: [AshJsonApi.Resource]

  json_api do
    type "dressing_room"
  end

  ets do
    private? false
  end

  attributes do
    uuid_primary_key :id

    attribute :room_id, :string do
      allow_nil? false
      public? true
    end

    attribute :open_weekdays, {:array, :string} do
      allow_nil? false
      default []
      public? true
    end

    attribute :slot_duration_minutes, :integer do
      allow_nil? false
      default 90
      public? true
    end
  end

  identities do
    identity :unique_room_id, [:room_id] do
      pre_check_with LoylyOracle.BookingCore
    end
  end

  actions do
    defaults [:read, :destroy]

    create :create do
      primary? true
      accept [:room_id, :open_weekdays, :slot_duration_minutes]
    end
  end
end
