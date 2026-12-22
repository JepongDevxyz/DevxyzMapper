# DevxyzMapper — Sydney VPS one-paste

Isang paste lang sa Lightsail terminal. Ang script ang gagawa ng lahat:
install ng screening service (systemd, port 8791) + Singapore screening
agad (hanggang 8 candidates) sa separate URnetwork account.

## 3 hakbang mo, Jepong

1. **API key ng SEPARATE account.** Buksan ang ur.io, mag-login sa
   **bagong account** (hindi main), Account Settings → gumawa ng API key
   (`urn_...`), i-copy. Kung nawala mo ang unang key, gumawa lang ng bago —
   puwede, at yung luma ay puwede mong i-revoke sa settings.
   Huwag i-paste ang key sa chat; sa terminal prompt lang ng script.
2. **I-paste ang buong `devxyzmapper-sydney-once.sh`** sa Lightsail browser
   terminal ng Sydney VPS (`devxyz-vpn`), Enter. Hihingin nito ang key
   nang nakatago (walang lalabas habang nagta-type/paste), tapos tatakbo
   nang kusa: verify → install → health check → Singapore screening.
   Mga 3–6 minuto ang screening (13s pagitan bawat candidate).
3. **Buksan ang port.** Lightsail console → instance → Networking →
   IPv4 Firewall → Add rule → Custom, TCP, **8791**. Para maabot ng
   DevxyzMapper app sa phone mo ang service. Ang MAPPER_TOKEN na ipi-print
   ng script (isang beses) ang ilalagay mo sa app Settings kasama ng
   backend URL na `http://13.238.120.52:8791`.

## Ano ang success output

- `Key OK. Balance response natanggap.`
- Health JSON na may `"mode": "live"` at safety locks lahat true.
- Balance bago at pagkatapos (maliit lang ang mababawas; egress reads lang).
- Bawat candidate: tier (residential/carrier/datacenter/unknown), verdict,
  exit IP, city, ISP, ms.
- `WINNER: residential <city> <ISP> <exit IP>` kung may pumasa, plus
  **masked** export (`https://dem••••••@host:443` style). Walang full
  proxy URL sa output by default.
- `MAPPER_TOKEN` at backend URL sa dulo.

Kung `WALANG WINNER` ang lumabas, totoo yun: walang residential candidate
na pumasa sa 8, fail-closed, walang fallback na ginamit. I-screenshot ang
output at ipadala kay Spidey; puwedeng i-paste ulit ang script para
mag-screen ulit (idempotent, hindi papalitan ang MAPPER_TOKEN).

## Winner export para sa Hidder

Ang full proxy URL ay nasa `/opt/devxyzmapper/winner.json` (mode 600) at
sa service export na may token. Ang script ay magpi-print ng exact command
na patatakbuhin mo sa terminal para makita ang full URL; i-paste ang
`proxy_url` sa DevxyzHidder → My Servers → + Add → Host field.
Huwag i-share ang full URL kahit kanino; token ang laman niyan.

## Safety

- Separate account lang. Main account at Hong Kong proxy, hindi gagalawin.
- Sarili lang na ginawang proxies ang binubura; walang list-and-delete.
- Key: hidden prompt, env file `/opt/devxyzmapper/env` mode 600 root-owned,
  hindi ini-echo, hindi nilo-log, wala sa command line.
- Residential lang ang puwedeng manalo; datacenter/carrier/unknown, reject.

## Troubleshooting

- **"hindi nagsisimula sa urn_"** — maling na-paste. I-paste ulit ang script,
  tapos ang key ng separate account.
- **"tinanggihan ang key"** — baka key ng main account o revoked na.
  Gumawa ng bagong key sa separate account settings.
- **"hindi sumagot ang service"** — `sudo systemctl status devxyzmapper`
  at `sudo journalctl -u devxyzmapper -n 50`, i-screenshot kay Spidey.
- **App hindi maka-connect** — check na bukas ang Lightsail TCP 8791 at
  tama ang backend URL + MAPPER_TOKEN sa app Settings, mock mode OFF.
- **Screening job failed** — exact error ang ipi-print ng script;
  i-screenshot at ipadala kay Spidey. Walang winner na ginawa pag failed.
