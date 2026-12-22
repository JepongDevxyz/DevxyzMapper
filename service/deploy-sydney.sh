#!/usr/bin/env bash
# DevxyzMapper service — one-paste deploy for Jepong's Sydney VPS.
# DOCUMENTED ONLY. Not run yet. Jepong pastes this herself in the
# Lightsail terminal when she says go; Spidey has no SSH password.
#
# What it does:
#   1. Installs the service to /opt/devxyzmapper (mock mode first).
#   2. Generates a random MAPPER_TOKEN, prints it ONCE for the app.
#   3. Runs it as a systemd service on port 8791.
#   4. Prints the health check. Mock mode until the auth-code handoff:
#      live mode is a separate, explicit step (see README).
# The URnetwork API key is NEVER in this script. Live mode later reads
# URN_API_KEY from /opt/devxyzmapper/env (mode 600, created by Jepong).
set -euo pipefail

sudo mkdir -p /opt/devxyzmapper
# mapper_service.py must be uploaded/copied next to this script first,
# or fetched from the DevxyzMapper repo once Jepong approves the push.
sudo cp "$(dirname "$0")/mapper_service.py" /opt/devxyzmapper/

if [ ! -f /opt/devxyzmapper/env ]; then
  TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
  printf 'MAPPER_TOKEN=%s\n' "$TOKEN" | sudo tee /opt/devxyzmapper/env >/dev/null
  sudo chmod 600 /opt/devxyzmapper/env
  echo "MAPPER_TOKEN (ilagay sa DevxyzMapper app Settings, isang beses lang):"
  echo "$TOKEN"
fi

sudo tee /etc/systemd/system/devxyzmapper.service >/dev/null <<'UNIT'
[Unit]
Description=DevxyzMapper screening service
After=network.target

[Service]
EnvironmentFile=/opt/devxyzmapper/env
ExecStart=/usr/bin/python3 /opt/devxyzmapper/mapper_service.py --host 0.0.0.0 --port 8791
Restart=on-failure
User=nobody
WorkingDirectory=/opt/devxyzmapper

[Install]
WantedBy=multi-user.target
UNIT

sudo systemctl daemon-reload
sudo systemctl enable --now devxyzmapper
sleep 1
curl -s http://127.0.0.1:8791/health; echo
echo "OK: mock mode. Buksan ang Lightsail firewall TCP 8791 para sa app."
echo "Live mode: hiwalay na hakbang pagkatapos ng auth-code handoff (README)."
