FROM clojure:temurin-21-tools-deps

ARG CMDSTAN_VERSION=2.40.0
ENV STAN_HOME=/opt/cmdstan/cmdstan-${CMDSTAN_VERSION}

RUN apt-get update && apt-get install -y --no-install-recommends \
      build-essential curl ca-certificates make g++ \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /opt/cmdstan \
    && curl -fsSL "https://github.com/stan-dev/cmdstan/releases/download/v${CMDSTAN_VERSION}/cmdstan-${CMDSTAN_VERSION}.tar.gz" \
       | tar -xz -C /opt/cmdstan \
    && make -C "${STAN_HOME}" build -j"$(nproc)"

WORKDIR /plugin
COPY deps.edn ./
RUN clojure -P
COPY stan ./stan
COPY src ./src
COPY bin ./bin

ENTRYPOINT ["/plugin/bin/loyly-posterior"]
