#!/usr/bin/env bash
set -euo pipefail

URL="${1:-}"
if [ -z "$URL" ]; then
  echo "Usage: $0 <local-proxy-stream-url>"
  exit 1
fi

echo "🎬 Probing Range & CORS headers on: $URL"
HEADERS="$(curl -sSI -H 'Range: bytes=0-1023' "$URL")"
echo "$HEADERS"

echo "$HEADERS" | grep -qiE '^HTTP/.* 206' || { echo "❌ Expected HTTP 206 Partial Content"; exit 1; }
echo "$HEADERS" | grep -qi '^Content-Range:[[:space:]]*bytes 0-1023/' || { echo "❌ Missing or invalid Content-Range header"; exit 1; }
echo "$HEADERS" | grep -qi '^Access-Control-Allow-Origin:' || { echo "❌ Missing Access-Control-Allow-Origin header (required for WebGL Anime4K)"; exit 1; }

echo "✅ Local stream proxy passed HTTP 206 Range & WebGL CORS probe."
