# Reproducible Elixir + OTP container for the docs-site Pure-Ash ETS design compiler
# Builds and runs `mix test` (ExUnit + StreamData property invariants) with zero
# database, zero Phoenix, and zero external runtime services.
FROM elixir:1.18-otp-27-alpine

ENV MIX_ENV=test \
    LANG=C.UTF-8

WORKDIR /workspace/docs-site-ash-oracle

RUN mix local.hex --force && \
    mix local.rebar --force

COPY mix.exs ./
RUN mix deps.get

COPY config ./config
RUN mix deps.compile

COPY lib ./lib
COPY test ./test

RUN mix compile --warnings-as-errors

CMD ["mix", "test", "--trace"]
