# CONTINUUM console image. Build from console/: docker build -t continuum-console .
# No secret is compiled in; the session secret and the API URL are run-time environment variables.
FROM node:22-alpine AS build
ENV NODE_OPTIONS=--max-old-space-size=1024 NEXT_TELEMETRY_DISABLED=1
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build && npm prune --omit=dev

FROM node:22-alpine
ARG CONTINUUM_REVISION=local
LABEL org.opencontainers.image.revision=$CONTINUUM_REVISION       org.opencontainers.image.title="CONTINUUM console"
# The runtime never needs npm: remove the package manager the base image bundles (its own dependencies carried one
# critical and 32 high findings in Trivy) and start Next.js with node directly. Also pick up fixed OS packages.
RUN apk upgrade --no-cache  && rm -rf /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/corepack /usr/local/bin/npm /usr/local/bin/npx /usr/local/bin/corepack /opt/yarn* /usr/local/bin/yarn*  && addgroup -S console && adduser -S console -G console
WORKDIR /app
ENV NODE_ENV=production PORT=3100 NEXT_TELEMETRY_DISABLED=1 CONTINUUM_REVISION=$CONTINUUM_REVISION
COPY --from=build --chown=console:console /app/.next ./.next
COPY --from=build --chown=console:console /app/node_modules ./node_modules
COPY --from=build --chown=console:console /app/package.json ./package.json
# `next start` reads run-time options (poweredByHeader: false) from the config file itself; without it the server
# falls back to defaults and sends "X-Powered-By: Next.js". The response headers are compiled into .next already.
COPY --from=build --chown=console:console /app/next.config.ts ./next.config.ts
USER console
EXPOSE 3100
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
  CMD wget -qO- http://127.0.0.1:3100/ >/dev/null || exit 1
# Idle connections must outlive those of the proxy in front (Caddy keeps them 2 minutes). With Node's default of 5
# seconds the proxy can send a request on a connection that is just closing; a POST is not retried and fails with 502.
CMD ["node", "node_modules/next/dist/bin/next", "start", "-p", "3100", "--keepAliveTimeout", "130000"]
