FROM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
# An explicit process variable takes precedence over any Vite dotenv file.
RUN VITE_AUTH_MODE=production npm run build

FROM caddy:2.11-alpine
COPY --from=build /app/dist /srv
COPY Caddyfile /etc/caddy/Caddyfile
