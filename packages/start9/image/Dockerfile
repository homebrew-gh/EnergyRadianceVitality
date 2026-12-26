# Context is the repository's root (see startos/manifest dockerBuild.workdir).
FROM node:22-bookworm-slim AS web
WORKDIR /src/apps/web/web
# The web app has the server's built-in catalogs in it.
COPY server/catalogs /src/server/catalogs
COPY apps/web/web/package.json apps/web/web/package-lock.json ./
RUN npm ci
COPY apps/web/web/ ./
RUN VITE_BACKEND=server npx vite build --outDir dist-server

# The version server/rust-toolchain.toml pins.
FROM rust:1.93.1-bookworm AS server
WORKDIR /src/server
COPY server/Cargo.toml server/Cargo.lock ./
COPY server/src ./src
COPY server/catalogs ./catalogs
RUN cargo build --release --locked

FROM debian:bookworm-slim
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates tzdata \
 && rm -rf /var/lib/apt/lists/*
COPY --from=server /src/server/target/release/erv /usr/local/bin/erv
COPY packages/start9/image/entrypoint.sh /usr/local/bin/erv-run
RUN chmod 755 /usr/local/bin/erv /usr/local/bin/erv-run
COPY --from=web /src/apps/web/web/dist-server /srv/dist
RUN chmod -R a+rX /srv/dist
ENV ERV_DATA=/data/server \
    ERV_LISTEN=0.0.0.0:3000 \
    ERV_WEB_ROOT=/srv/dist
EXPOSE 3000
ENTRYPOINT ["/usr/local/bin/erv-run"]
CMD ["serve"]
