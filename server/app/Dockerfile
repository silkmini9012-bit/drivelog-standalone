# 테슬라 공식 서명 도구(tesla-jws)를 소스에서 빌드 (x86·ARM 모두)
FROM golang:alpine AS jws
RUN go install github.com/teslamotors/vehicle-command/cmd/tesla-jws@latest

FROM node:22-alpine
RUN apk add --no-cache openssl tzdata
ENV TZ=Asia/Seoul
COPY --from=jws /go/bin/tesla-jws /usr/local/bin/tesla-jws
WORKDIR /app
COPY package.json ./
RUN npm install --omit=dev --no-audit --no-fund
COPY . .
CMD ["node", "server.js"]
