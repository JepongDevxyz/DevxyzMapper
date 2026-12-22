#!/usr/bin/env bash
# Run DevxyzMapper service on Spidey's computer (mock mode).
# Jepong's phone cannot reach this directly — see README "honest limits".
set -euo pipefail
cd "$(dirname "$0")"
exec python3 mapper_service.py --host 127.0.0.1 --port 8791
