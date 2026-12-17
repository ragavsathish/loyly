import Config

config :loyly_oracle,
  ash_domains: [
    LoylyOracle.BookingCore,
    LoylyOracle.SlotLifecycle
  ]

config :ash,
  default_string_length_count: :codepoints,
  tracer: [LoylyOracle.OtelTracer],
  include_embedded_source_by_default?: false,
  default_page_type: :keyset,
  policies: [no_filter_static_forbidden_reads?: false]

config :logger, level: :warning
