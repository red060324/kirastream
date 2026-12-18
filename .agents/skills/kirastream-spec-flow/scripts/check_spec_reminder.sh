#!/bin/sh
exec python3 "$(dirname "$0")/../../../scripts/agent_check.py" --hook
