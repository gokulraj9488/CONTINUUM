# CONTINUUM console image. Build from console/: docker build -t continuum-console .
# No secret is compiled in; the session secret and the API URL are run-time environment variables.
FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build && npm prune --omit=dev

FROM node:22-alpine
RUN addgroup -S console && adduser -S console -G console
WORKDIR /app
ENV NODE_ENV=production PORT=3100
COPY --from=build --chown=console:console /app/.next ./.next
COPY --from=build --chown=console:console /app/node_modules ./node_modules
COPY --from=build --chown=console:console /app/package.json ./package.json
USER console
EXPOSE 3100
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
  CMD wget -qO- http://127.0.0.1:3100/ >/dev/null || exit 1
CMD ["npx", "next", "start", "-p", "3100"]
