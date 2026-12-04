FROM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
# An explicit process variable takes precedence over any Vite dotenv file.
RUN VITE_AUTH_MODE=production npm run build

FROM caddy:2.11.9-alpine@sha256:003a97808e781aa9f7e75cc2f43d34d461099031faf5e20faefb9f61126836f0
RUN apk upgrade --no-cache busybox busybox-binsh ssl_client libcrypto3 libssl3
COPY --from=build /app/dist /srv
COPY Caddyfile /etc/caddy/Caddyfile
