#!/bin/sh
exec python3 -B "$(dirname "$0")/../../../scripts/agent_check.py" --hook
