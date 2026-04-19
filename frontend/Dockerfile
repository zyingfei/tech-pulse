FROM node:22-alpine AS build

WORKDIR /workspace/frontend

COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci

COPY frontend/codegen.mjs frontend/tsconfig.json frontend/vite.config.ts frontend/index.html ./
COPY frontend/src ./src
COPY frontend/public ./public
COPY services/gateway/src/main/resources/schema/schema.graphqls /workspace/services/gateway/src/main/resources/schema/schema.graphqls

ARG VITE_GRAPHQL_ENDPOINT=http://localhost:8080/graphql
ENV VITE_GRAPHQL_ENDPOINT=${VITE_GRAPHQL_ENDPOINT}

RUN npm run build

FROM nginx:1.27-alpine

RUN apk add --no-cache curl

COPY --from=build /workspace/frontend/dist /usr/share/nginx/html

EXPOSE 80
