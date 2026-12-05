FROM node:22-alpine AS build
WORKDIR /app
COPY server/package.json server/package-lock.json* ./
RUN npm install --include=dev --no-audit --no-fund
COPY server/tsconfig.json server/server.ts ./
COPY server/src ./src
COPY server/wwwroot ./wwwroot
RUN npm run build && npm prune --omit=dev

FROM node:22-alpine
WORKDIR /app
COPY --from=build /app/package.json ./
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/server.ts ./server.ts
COPY --from=build /app/src ./src
COPY --from=build /app/wwwroot ./wwwroot
RUN mkdir -p data && chown -R node:node /app
USER node
ENV NODE_ENV=production
ENV PORT=5080
EXPOSE 5080
CMD ["node", "--import", "tsx", "server.ts"]
