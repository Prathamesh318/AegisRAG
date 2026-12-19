# ============================================================
# Client App — React + Vite + TypeScript (Multi-Stage)
# ============================================================

# ── Stage 1: Build ──
FROM node:20-alpine AS builder
WORKDIR /app

COPY package.json ./
RUN npm install --fetch-timeout=120000 --fetch-retries=5

COPY tsconfig.json vite.config.ts index.html ./
COPY src/ src/
RUN npm run build

# ── Stage 2: Runtime ──
FROM nginx:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=builder /app/dist /usr/share/nginx/html

EXPOSE 80
CMD ["nginx", "-g", "daemon off;"]
