# Multi-stage minimal production image for KiraStream Go Cloud API
FROM golang:1.22-alpine AS builder
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY . .
RUN CGO_ENABLED=0 GOOS=linux go build -trimpath -ldflags="-s -w" -o /out/kirastream-api ./cmd/server

FROM alpine:3.20
LABEL io.kirastream.ota-format="1"
RUN apk add --no-cache ca-certificates tzdata && adduser -D -u 10001 kirastream
WORKDIR /app
COPY --from=builder /out/kirastream-api /usr/local/bin/kirastream-api
RUN mkdir -p /data && chown -R kirastream:kirastream /data
USER kirastream
EXPOSE 8080
ENV KIRASTREAM_API_ADDR=":8080" \
    KIRASTREAM_DATA_DIR="/data"
HEALTHCHECK --interval=30s --timeout=3s --retries=3 CMD wget -qO- http://127.0.0.1:8080/healthz || exit 1
ENTRYPOINT ["/usr/local/bin/kirastream-api"]
