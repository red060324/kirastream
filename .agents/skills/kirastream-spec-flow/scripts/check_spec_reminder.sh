#!/bin/sh
# Advisory only. A missing runtime must never block a request or issue a grant.
if result=$(python3 -B "$(dirname "$0")/../../../scripts/agent_check.py" --hook); then
  printf '%s\n' "$result"
else
  printf '{}\n'
fi
