# Multi-stage production build for KiraStream Web Admin Console
FROM node:22-alpine AS builder
WORKDIR /repo
COPY package.json package-lock.json ./
COPY packages/shared-types/package.json packages/shared-types/
COPY apps/admin/package.json apps/admin/
RUN npm ci --workspace=@kirastream/shared-types --workspace=@kirastream/admin
COPY packages/shared-types packages/shared-types
COPY apps/admin apps/admin
ARG VITE_API_BASE_URL=""
ENV VITE_API_BASE_URL=${VITE_API_BASE_URL}
RUN npm --workspace=@kirastream/admin run build

FROM nginx:1.27-alpine
COPY --from=builder /repo/apps/admin/dist /usr/share/nginx/html
EXPOSE 80
