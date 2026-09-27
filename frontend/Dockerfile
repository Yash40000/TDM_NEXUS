# Scenara console (Next.js) as a standalone Node server.
# Build from the repo root:  docker build -f frontend/Dockerfile frontend
ARG NODE_VERSION=22

# ---- dependencies ----
FROM node:${NODE_VERSION}-alpine AS deps
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund

# ---- build ----
FROM node:${NODE_VERSION}-alpine AS build
WORKDIR /app
# Where /api/* goes when a request reaches Next.js directly. Baked in at build time.
# Behind the Caddy gateway /api/* goes straight to the API and this is only a fallback.
ARG FORGETDM_API_BASE=http://forgetdm:8088
ENV FORGETDM_API_BASE=${FORGETDM_API_BASE} \
    NEXT_TELEMETRY_DISABLED=1
COPY --from=deps /app/node_modules ./node_modules
COPY . .
RUN mkdir -p public && npm run build \
    && find .next -type f -name '*.map' -delete

# ---- run ----
FROM node:${NODE_VERSION}-alpine AS run
WORKDIR /app
ENV NODE_ENV=production \
    NEXT_TELEMETRY_DISABLED=1 \
    HOSTNAME=0.0.0.0 \
    PORT=3000
COPY --from=build --chown=node:node /app/.next/standalone ./
COPY --from=build --chown=node:node /app/.next/static ./.next/static
COPY --from=build --chown=node:node /app/public ./public
USER node
EXPOSE 3000
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
  CMD wget -qO- http://127.0.0.1:3000/login >/dev/null || exit 1
CMD ["node", "server.js"]
