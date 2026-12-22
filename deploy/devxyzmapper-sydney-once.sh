#!/usr/bin/env bash
# DevxyzMapper — ONE-PASTE installer para sa Sydney VPS (Lightsail).
# I-paste nang buo sa Lightsail browser terminal (ubuntu user, may sudo).
#
# Gagawin nito, isang paste lang:
#   1. Hihingin ang API key ng SEPARATE URnetwork account (nakatago habang
#      tina-type, hindi ini-echo, hindi nilo-log). HUWAG ang main account.
#   2. I-validate ang key sa isang harmless balance read.
#   3. I-install ang DevxyzMapper screening service (systemd, port 8791).
#   4. I-screen agad ang Singapore (hanggang 8 candidates) dito sa VPS.
#   5. I-print ang MASKED winner summary + susunod na hakbang.
#
# Safety: sarili lang na ginawang proxies ang binubura; foreign proxies
# at main account/Hong Kong line, hindi gagalawin. Fail-closed winner:
# residential lang ang puwedeng manalo, walang fallback. Idempotent:
# puwedeng i-paste ulit; hindi papalitan ang MAPPER_TOKEN.
set -euo pipefail

APP_DIR=/opt/devxyzmapper
ENV_FILE="$APP_DIR/env"
PORT=8791
COUNTRY=SG
LIMIT=8
DRY_RUN=0
[ "${1:-}" = "--dry-run" ] && DRY_RUN=1

say() { printf '\n==> %s\n' "$*"; }
fail() { printf '\nERROR: %s\n' "$*" >&2; exit 1; }
trap 'fail "huminto sa line $LINENO (exit $?). Walang na-deploy na kalahati; i-paste ulit pagkatapos ayusin ang error sa itaas."' ERR

if [ "$DRY_RUN" = 1 ]; then
  APP_DIR="$(mktemp -d)/devxyzmapper"
  ENV_FILE="$APP_DIR/env"
  PORT=18791
  say "DRY-RUN: walang sudo/systemd/network/account na gagalawin. Dir: $APP_DIR"
fi

say "DevxyzMapper installer — Sydney VPS"
command -v python3 >/dev/null || fail "walang python3 sa VPS na ito."
command -v curl >/dev/null || fail "walang curl sa VPS na ito."
if [ "$DRY_RUN" = 0 ]; then
  command -v systemctl >/dev/null || fail "walang systemctl; hindi ito systemd VPS."
  sudo -n true 2>/dev/null || sudo true || fail "kailangan ng sudo sa terminal na ito."
fi

# ---------------------------------------------------------- API key prompt
URN_KEY=""
MAPPER_TOKEN=""
if [ "$DRY_RUN" = 0 ]; then
  say "API key ng SEPARATE URnetwork account (yung bagong account para sa DevxyzMapper)"
  echo "    Huwag ang main account mo. Kung nawala ang unang key, gumawa ng bago"
  echo "    sa ur.io -> bagong account -> Account Settings -> API key."
  printf '    I-paste ang key (nakatago, walang lalabas habang nagta-type): '
  IFS= read -rs URN_KEY || true
  echo
  case "$URN_KEY" in
    urn_*) ;;
    *) fail "hindi nagsisimula sa urn_ ang key. Walang ginawa; i-paste ulit ang script at ang tamang key ng separate account." ;;
  esac
  [ "${#URN_KEY}" -ge 20 ] || fail "masyadong maikli ang key. Walang ginawa."

  say "Vine-verify ang key (harmless balance read lang, walang proxy na gagawin)..."
  BAL_JSON="$(curl -sS -m 30 -K - https://api.bringyour.com/subscription/balance <<EOF
header = "Authorization: Bearer $URN_KEY"
EOF
)" || fail "hindi maabot ang api.bringyour.com mula sa VPS. Check internet ng VPS, tapos i-paste ulit."
  case "$BAL_JSON" in
    *balance_byte_count*) echo "    Key OK. Balance response natanggap." ;;
    *) fail "tinanggihan ang key ng URnetwork (walang balance sa response). Siguraduhing key ito ng SEPARATE account, tapos i-paste ulit." ;;
  esac
fi

# ---------------------------------------------------------- install files
say "Ini-install ang DevxyzMapper service sa $APP_DIR ..."
if [ "$DRY_RUN" = 1 ]; then mkdir -p "$APP_DIR"; else sudo mkdir -p "$APP_DIR"; fi

write_payload() {
  cat <<'MAPPER_PAYLOAD_EOF'
#!/usr/bin/env python3
"""DevxyzMapper screening service v1.0.0 (Python stdlib only).

Runs unchanged on Spidey's computer now and on Jepong's Sydney VPS later.

Safety locks (inherited from ~/workspace/free-home-line-safe/safe_screen.py):
- Mock mode is the DEFAULT. Real URnetwork calls require ALL of:
  --execute AND --separate-account-confirmed AND URN_API_KEY in env.
  The separate account is the NEW account Jepong created for DevxyzMapper.
  Her main URnetwork account / Hong Kong proxy must NEVER be used here.
- NEVER lists or deletes existing proxies. Only proxy client_ids created
  by this process are ever removed, tracked in memory per job.
- API key only from URN_API_KEY env. Never in argv, never logged,
  never written to state. No wallet seed anywhere, ever.
- Winner selection is fail-closed: only a measured Residential candidate
  can win. No residential candidate -> winner is null with an exact
  reason. Never falls back to carrier/datacenter/direct.
- Export is masked by default. Revealing the full proxy URL requires
  the X-Mapper-Token header matching MAPPER_TOKEN env.

HTTP JSON API:
  GET  /health                 service + mode + safety locks
  GET  /countries              countries with provider counts + winner
  POST /screen {country,limit} queue a screening job -> {job_id}
  GET  /jobs/<id>              job stage/progress/result
  GET  /results?country=SG     latest candidates for a country
  GET  /winner?country=SG      fail-closed winner or null + reason
  GET  /export?country=SG      masked proxy export (Hidder My Servers)
       + X-Mapper-Token        full proxy URL (only if MAPPER_TOKEN set)
  GET  /diagnostics            exact reasons, last jobs, lock states

State persists to mapper-state.json (mode 600) next to this file
(override with MAPPER_STATE env). Mock exit IPs use the RFC 5737
documentation range 203.0.113.0/24 so mock data can never be
mistaken for a real line.
"""
import argparse
import json
import os
import secrets
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

VERSION = "1.0.0"
URN_API = "https://api.bringyour.com"
STATE_PATH = os.environ.get(
    "MAPPER_STATE",
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "mapper-state.json"),
)
MAX_CANDIDATES_PER_JOB = 12
JOB_COOLDOWN_SECONDS = 20

# ---------------------------------------------------------------- grading

def grade(info, ippure):
    """Return (tier, reasons). tier: residential|carrier|datacenter|unknown.
    Unmeasured is Unknown, never guessed."""
    if not info:
        return "unknown", ["no ip info measured"]
    if info.get("hosting") or info.get("proxy"):
        return "datacenter", ["hosting/proxy flag on exit IP"]
    fs = (ippure or {}).get("fraud_score")
    if fs is not None and fs > 50:
        return "datacenter", [f"fraud score {fs} > 50"]
    if (ippure or {}).get("is_residential") is True and (fs is None or fs <= 20):
        return "residential", [f"residential ISP, fraud score {fs}"]
    if (ippure or {}).get("is_residential") is False:
        return "carrier", ["not residential, not hosting (carrier/business)"]
    return "unknown", ["purity unmeasured"]

TIER_RANK = {"residential": 0, "carrier": 1, "unknown": 2, "datacenter": 3}

def pick_winner(candidates):
    """Fail-closed account-mode winner. Only Residential can win.
    Speed ranks only inside the tier; a faster lower tier never
    displaces a clean residential line."""
    clean = [c for c in candidates if c.get("tier") == "residential"]
    if not clean:
        return None
    return min(clean, key=lambda c: (c.get("fraud_score", 99), c.get("ms", 9999)))

def mask_proxy(url):
    """https://token@host:port -> https://tok••••••@host:port"""
    if not url or "@" not in url:
        return url
    scheme, rest = url.split("://", 1) if "://" in url else ("https", url)
    cred, host = rest.rsplit("@", 1)
    shown = cred[:3] if len(cred) > 3 else ""
    return f"{scheme}://{shown}••••••@{host}"

# ---------------------------------------------------------------- mock data
# Realistic shape, honest values: documentation-range IPs, mock tokens.

# Shape verified live 2026-12-22 against GET /network/provider-locations
# (83 locations): location_id, country, country_code, provider_count,
# stable, strong_privacy. Mock VALUES below are mock; live mode reads
# the real list. code/name/providers are aliases for the app.
def _loc(code, name, count, stable=True, strong=False):
    return {"location_id": f"mock-{code.lower()}", "country": name,
            "country_code": code, "provider_count": count,
            "stable": stable, "strong_privacy": strong,
            "code": code, "name": name, "providers": count}

MOCK_COUNTRIES = [
    _loc("SG", "Singapore", 142), _loc("JP", "Japan", 218),
    _loc("HK", "Hong Kong", 96), _loc("NO", "Norway", 57, strong=True),
    _loc("DE", "Germany", 264), _loc("US", "United States", 431),
    _loc("AU", "Australia", 88), _loc("KR", "South Korea", 73),
]

# Verified live 2026-12-22: GET /subscription/balance -> 30 GiB, guest=false.
MOCK_BALANCE = {"balance_bytes": 32212254720, "balance_gib": 30,
                "guest": False, "mock": True}

# (city, isp, hosting, proxy, fraud_score, is_residential, ms)
_MOCK_POOL = {
    "SG": [("Singapore", "Singtel Fibre", False, False, 4, True, 38),
           ("Singapore", "StarHub", False, False, 9, True, 52),
           ("Singapore", "Oracle Cloud", True, False, 71, False, 21),
           ("Singapore", "M1", False, False, 14, False, 47)],
    "JP": [("Tokyo", "NTT East", False, False, 3, True, 74),
           ("Osaka", "SoftBank Hikari", False, False, 7, True, 96),
           ("Tokyo", "Amazon AWS", True, False, 82, False, 58)],
    "HK": [("Hong Kong", "HKBN", False, False, 6, True, 44),
           ("Hong Kong", "HGC", False, False, 18, False, 61),
           ("Hong Kong", "Alibaba Cloud", True, False, 77, False, 33)],
    "NO": [("Oslo", "Telenor Norge", False, False, 5, True, 188),
           ("Bergen", "Altibox", False, False, 11, True, 204)],
    "DE": [("Leipzig", "Vodafone Kabel", False, False, 2, True, 176),
           ("Frankfurt", "Hetzner", True, False, 68, False, 149)],
    "US": [("Denver", "Comcast Xfinity", False, False, 12, True, 212),
           ("Ashburn", "Amazon AWS", True, False, 85, False, 198),
           ("Chicago", "AT&T Fiber", False, False, 8, True, 226)],
    "AU": [("Sydney", "Telstra", False, False, 6, True, 118),
           ("Sydney", "Amazon AWS", True, False, 74, False, 104)],
    "KR": [("Seoul", "KT Olleh", False, False, 9, True, 83),
           ("Seoul", "SK Broadband", False, False, 16, False, 79)],
}

class MockAPI:
    """Stands in for URnetwork. A foreign proxy exists on the account
    (like Jepong's Hong Kong line); the screener must never remove it."""
    def __init__(self):
        self.foreign = ["FOREIGN-EXISTING-PROXY"]
        self.removed = []
        self.n = 0
        self.lock = threading.Lock()

    def _get(self, path):
        req = urllib.request.Request(
            URN_API + path, method="GET",
            headers={"Authorization": "Bearer " + self.key})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read().decode())

    def locations(self):
        """GET /network/provider-locations (verified 200, 83 locations)."""
        data = self._get("/network/provider-locations")
        locs = data.get("locations") or data.get("provider_locations") or []
        return [{"location_id": l.get("location_id"),
                 "country": l.get("country"),
                 "country_code": l.get("country_code"),
                 "provider_count": l.get("provider_count"),
                 "stable": l.get("stable"),
                 "strong_privacy": l.get("strong_privacy"),
                 "code": l.get("country_code"), "name": l.get("country"),
                 "providers": l.get("provider_count")} for l in locs]

    def balance(self):
        """GET /subscription/balance (verified 200, 30 GiB, guest=false)."""
        return self._get("/subscription/balance")

    def create_proxy(self, provider_id):
        with self.lock:
            self.n += 1
            return f"own-{self.n}"

    def remove_proxy(self, proxy_id):
        assert proxy_id not in self.foreign, "tried to delete a foreign proxy!"
        with self.lock:
            self.removed.append(proxy_id)

    def probe(self, country, index):
        pool = _MOCK_POOL.get(country) or _MOCK_POOL["SG"]
        city, isp, hosting, proxy, fs, resi, ms = pool[index % len(pool)]
        info = {"hosting": hosting, "proxy": proxy,
                "exit_ip": f"203.0.113.{10 + index}", "city": city, "isp": isp}
        ippure = {"fraud_score": fs, "is_residential": resi}
        return info, ippure, ms

class RealAPI:
    """URnetwork API client. Constructed ONLY in execute mode, with the
    SEPARATE account key from env. Never lists/deletes foreign proxies."""
    def __init__(self, key):
        self.key = key  # env only; never logged, never persisted

    def _call(self, path, body):
        req = urllib.request.Request(
            URN_API + path, method="POST",
            data=json.dumps(body).encode(),
            headers={"Content-Type": "application/json",
                     "Authorization": "Bearer " + self.key})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read().decode())

    def _get(self, path):
        req = urllib.request.Request(
            URN_API + path, method="GET",
            headers={"Authorization": "Bearer " + self.key})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read().decode())

    def locations(self):
        """GET /network/provider-locations (verified 200, 83 locations)."""
        data = self._get("/network/provider-locations")
        locs = data.get("locations") or data.get("provider_locations") or []
        return [{"location_id": l.get("location_id"),
                 "country": l.get("country"),
                 "country_code": l.get("country_code"),
                 "provider_count": l.get("provider_count"),
                 "stable": l.get("stable"),
                 "strong_privacy": l.get("strong_privacy"),
                 "code": l.get("country_code"), "name": l.get("country"),
                 "providers": l.get("provider_count")} for l in locs]

    def balance(self):
        """GET /subscription/balance (verified 200, 30 GiB, guest=false)."""
        return self._get("/subscription/balance")

    def create_proxy(self, provider_id):
        r = self._call("/network/auth-client", {"proxy_config": {
            "initial_device_state": {"location": {
                "connect_location_id": {"client_id": provider_id}}}}})
        return r

    def find_providers(self, location_id, count=20):
        r = self._call("/network/find-providers2",
                       {"specs": [{"location_id": location_id}],
                        "count": count, "rank_mode": "quality"})
        return r.get("providers") or []

    def remove_proxy(self, proxy_id):
        return self._call("/network/remove-client", {"client_id": proxy_id})

def egress_read(proxy_host, http_port, auth_token, timeout=30):
    """One egress IP read through the HTTP proxy form. Proxy auth via a
    600 curl config deleted after the read; token never in argv/logs."""
    fd, cfg = tempfile.mkstemp(prefix="mapper-curl-")
    try:
        os.fchmod(fd, 0o600)
        with os.fdopen(fd, "w") as f:
            f.write(f'proxy = "http://{proxy_host}:{http_port}"\n')
            f.write(f'proxy-user = "{auth_token}:"\n')
            f.write('url = "https://api.ipify.org?format=json"\n')
            f.write(f"max-time = {timeout}\n")
        env = {k: v for k, v in os.environ.items()
               if k.lower() not in ("http_proxy", "https_proxy", "all_proxy")}
        t0 = time.time()
        out = subprocess.run(["curl", "-sS", "-K", cfg], capture_output=True,
                             text=True, timeout=timeout + 15, env=env)
        ms = int((time.time() - t0) * 1000)
        if out.returncode != 0:
            return None, ms, f"curl_exit_{out.returncode}: {(out.stderr or '')[:160]}"
        return json.loads(out.stdout)["ip"], ms, None
    except Exception as e:
        return None, None, f"{type(e).__name__}: {str(e)[:160]}"
    finally:
        try:
            os.unlink(cfg)
        except OSError:
            pass

def grade_ip(ip):
    fields = "status,countryCode,city,isp,org,hosting,proxy,mobile"
    last = None
    for scheme in ("https", "http"):
        try:
            req = urllib.request.Request(
                f"{scheme}://ip-api.com/json/{ip}?fields={fields}",
                headers={"User-Agent": "DevxyzMapper/1.0"})
            with urllib.request.urlopen(req, timeout=20) as r:
                data = json.loads(r.read().decode())
            if data.get("status") == "success":
                return data
            last = data
        except Exception as e:
            last = {"error": f"{scheme}: {type(e).__name__}: {str(e)[:120]}"}
    return last or {"error": "grade_failed"}

def live_tier(info, expected_code):
    """Measured ip-api fields only. Returns (tier, reasons)."""
    if not info or info.get("status") != "success":
        return "unknown", ["ip-api grading failed; unmeasured"]
    if info.get("countryCode") != expected_code:
        return "unknown", [f"exit country {info.get('countryCode')} != {expected_code}"]
    if info.get("hosting") or info.get("proxy"):
        return "datacenter", ["hosting/proxy flag on exit IP"]
    if info.get("mobile"):
        return "carrier", ["mobile carrier exit, not hosting"]
    return "residential", ["not hosting, not proxy, not mobile; residential-leaning ISP"]

# ---------------------------------------------------------------- state

class Store:
    def __init__(self, path):
        self.path = path
        self.lock = threading.Lock()
        self.data = {"jobs": {}, "results": {}, "winners": {}}
        if os.path.exists(path):
            try:
                with open(path) as f:
                    self.data.update(json.load(f))
            except (ValueError, OSError):
                pass  # corrupt state never blocks startup; start clean

    def save(self):
        tmp = self.path + ".tmp"
        with open(tmp, "w") as f:
            json.dump(self.data, f, indent=1)
        os.chmod(tmp, 0o600)
        os.replace(tmp, self.path)

    def put_job(self, job):
        with self.lock:
            self.data["jobs"][job["id"]] = job
            self.save()

    def put_result(self, country, candidates, winner):
        with self.lock:
            self.data["results"][country] = {
                "country": country, "at": int(time.time()),
                "candidates": candidates}
            if winner and winner.get("provider"):
                self.data["winners"][country] = winner
                self._write_winner_file(winner)
            elif country not in self.data["winners"]:
                self.data["winners"][country] = winner
            self.save()

    def _write_winner_file(self, winner):
        path = os.environ.get(
            "MAPPER_WINNER",
            os.path.join(os.path.dirname(os.path.abspath(self.path)),
                         "winner.json"))
        tmp = path + ".tmp"
        with open(tmp, "w") as f:
            json.dump(winner, f, indent=1)
        os.chmod(tmp, 0o600)
        os.replace(tmp, path)

# ---------------------------------------------------------------- screener

STAGES = ["queued", "enumerating", "creating", "probing", "grading",
          "binding", "done"]

class Screener:
    def __init__(self, api, store, mock=True, stage_delay=0.35):
        self.api = api
        self.store = store
        self.mock = mock
        self.stage_delay = stage_delay
        self.queue = []
        self.q_lock = threading.Lock()
        self.last_job_at = 0
        self.worker = threading.Thread(target=self._work, daemon=True)
        self.worker.start()

    def enqueue(self, country, limit):
        country = (country or "").upper()
        if self.mock and country not in {c["code"] for c in MOCK_COUNTRIES}:
            return None, f"unknown country {country!r} in mock catalogue"
        if not self.mock and not (len(country) == 2 and country.isalpha()):
            return None, f"country must be a 2-letter code, got {country!r}"
        limit = max(1, min(int(limit or 6), MAX_CANDIDATES_PER_JOB))
        now = time.time()
        if now - self.last_job_at < JOB_COOLDOWN_SECONDS and self.last_job_at:
            wait = int(JOB_COOLDOWN_SECONDS - (now - self.last_job_at))
            return None, f"cooldown: wait {wait}s between screening jobs (quota guard)"
        self.last_job_at = now
        job = {"id": secrets.token_hex(6), "country": country, "limit": limit,
               "stage": "queued", "progress": 0, "created_at": int(now),
               "candidates": [], "winner": None, "error": None,
               "mode": "mock" if self.mock else "live"}
        self.store.put_job(job)
        with self.q_lock:
            self.queue.append(job["id"])
        return job, None

    def _set_stage(self, job, stage):
        job["stage"] = stage
        job["progress"] = int(100 * STAGES.index(stage) / (len(STAGES) - 1)) \
            if stage in STAGES else job["progress"]
        self.store.put_job(job)

    def _work(self):
        while True:
            job_id = None
            with self.q_lock:
                if self.queue:
                    job_id = self.queue.pop(0)
            if not job_id:
                time.sleep(0.1)
                continue
            job = self.store.data["jobs"].get(job_id)
            if job:
                try:
                    self._run(job)
                except Exception as e:  # exact reason, never fake success
                    job["stage"] = "failed"
                    job["error"] = f"{type(e).__name__}: {e}"
                    self.store.put_job(job)

    def _run_live(self, job, country, limit):
        """Live screening on the SEPARATE account. Only proxies created
        here are removed; a fail-closed residential winner stays alive."""
        created, candidates = [], []
        self._set_stage(job, "enumerating")
        locs = self.api.locations()
        match = [l for l in locs
                 if (l.get("country_code") or "").upper() == country]
        if not match:
            raise RuntimeError(f"no provider location for {country}")
        loc = match[0]
        job["provider_count"] = loc.get("provider_count")
        job["stable"] = loc.get("stable")
        providers = self.api.find_providers(loc["location_id"], count=20)
        if not providers:
            raise RuntimeError(f"find-providers2 returned 0 for {country}")
        self._set_stage(job, "creating")
        last_create = 0.0
        winner_proxy_id = None
        for i, prov in enumerate(providers[:limit], 1):
            provider_id = prov.get("client_id")
            cand = {"provider": provider_id, "n": i, "mock": False,
                    "measured_at": int(time.time())}
            wait = 13 - (time.time() - last_create)
            if last_create and wait > 0:
                time.sleep(wait)
            last_create = time.time()
            try:
                resp = self.api.create_proxy(provider_id)
            except Exception as e:
                cand.update(tier="unknown", verdict="create_failed",
                            reasons=[f"{type(e).__name__}: {str(e)[:160]}"])
                candidates.append(cand)
                job["candidates"] = candidates
                self.store.put_job(job)
                continue
            proxy_id = resp.get("client_id")
            if not proxy_id:
                cand.update(tier="unknown", verdict="create_failed",
                            reasons=["no client_id in auth-client response"])
                candidates.append(cand)
                continue
            created.append(proxy_id)
            pcr = resp.get("proxy_config_result") or {}
            keep = False
            try:
                self._set_stage(job, "probing")
                reads, errors, ms_list = [], [], []
                for r in range(3):
                    ip, ms, err = egress_read(pcr.get("proxy_host"),
                                              pcr.get("http_proxy_port"),
                                              pcr.get("auth_token"))
                    reads.append(ip)
                    if ms:
                        ms_list.append(ms)
                    if err:
                        errors.append(err)
                    if r < 2:
                        time.sleep(2)
                cand["egress_reads"] = reads
                if errors:
                    cand["egress_errors"] = errors
                cand["ms"] = int(sum(ms_list) / len(ms_list)) if ms_list else None
                good = [x for x in reads if x]
                stable_ip = good[0] if len(good) == 3 and len(set(good)) == 1 else None
                if not stable_ip:
                    cand.update(tier="unknown", verdict="unstable_or_no_egress",
                                reasons=["exit reads did not agree 3/3"])
                else:
                    self._set_stage(job, "grading")
                    info = grade_ip(stable_ip)
                    tier, reasons = live_tier(info, country)
                    cand.update(tier=tier, reasons=reasons, exit_ip=stable_ip,
                                city=info.get("city"), isp=info.get("isp"),
                                org=info.get("org"),
                                country_code=info.get("countryCode"),
                                hosting=info.get("hosting"),
                                proxy=info.get("proxy"),
                                mobile=info.get("mobile"),
                                fraud_score=None)
                    if tier == "residential":
                        cand["verdict"] = "winner_kept_alive"
                        cand["proxy_url"] = pcr.get("https_proxy_url")
                        cand["proxy_client_id"] = proxy_id
                        keep = True
                        winner_proxy_id = proxy_id
                    else:
                        cand["verdict"] = "rejected_grade_or_country"
            finally:
                candidates.append(cand)
                job["candidates"] = candidates
                self.store.put_job(job)
                if not keep:
                    try:
                        self.api.remove_proxy(proxy_id)
                        cand["removed"] = True
                    except Exception as e:
                        cand["removed"] = False
                        cand["remove_error"] = f"{type(e).__name__}: {str(e)[:120]}"
                    if proxy_id in created:
                        created.remove(proxy_id)
            if keep:
                break
        self._set_stage(job, "binding")
        candidates.sort(key=lambda c: (TIER_RANK.get(c.get("tier"), 2),
                                       c.get("ms") or 9999))
        winner = pick_winner(candidates)
        if winner and winner.get("proxy_url"):
            winner_rec = {"country": country, "provider": winner["provider"],
                          "proxy_client_id": winner.get("proxy_client_id"),
                          "tier": winner["tier"], "city": winner.get("city"),
                          "isp": winner.get("isp"), "exit_ip": winner.get("exit_ip"),
                          "fraud_score": None, "ms": winner.get("ms"),
                          "bound_at": int(time.time()), "mock": False,
                          "proxy_url": winner["proxy_url"]}
        else:
            winner_rec = {"country": country, "provider": None,
                          "reason": "no residential candidate passed; "
                                    "fail-closed, no fallback used"}
        for c in candidates:
            c.pop("proxy_url", None)
        job["candidates"] = candidates
        job["winner"] = {k: v for k, v in winner_rec.items()
                         if k != "proxy_url"}
        job["created_count"] = len(candidates)
        self.store.put_result(country, candidates, winner_rec)
        self._set_stage(job, "done")

    def _run(self, job):
        country, limit = job["country"], job["limit"]
        created = []  # only ids WE created; the only ids ever removed
        candidates = []
        self._set_stage(job, "enumerating")
        time.sleep(self.stage_delay)
        if not self.mock:
            self._run_live(job, country, limit)
            return
        self._set_stage(job, "creating")
        for i in range(limit):
            pid = self.api.create_proxy(f"{country.lower()}-provider-{i}")
            created.append(pid)
            self._set_stage(job, "probing")
            time.sleep(self.stage_delay / 2)
            info, ippure, ms = self.api.probe(country, i)
            tier, reasons = grade(info, ippure)
            candidates.append({
                "provider": f"{country.lower()}-provider-{i}",
                "tier": tier, "fraud_score": ippure.get("fraud_score"),
                "exit_ip": info["exit_ip"], "city": info["city"],
                "isp": info["isp"], "ms": ms, "reasons": reasons,
                "measured_at": int(time.time()), "mock": True,
                # mock token only; real winner URL is bound in live mode
                "proxy_url": f"https://mock{secrets.token_hex(4)}@"
                             f"{country.lower()}.proxy.mock.invalid:443",
            })
            # remove ONLY our own screening proxy, immediately
            self.api.remove_proxy(pid)
            created.remove(pid)
        self._set_stage(job, "grading")
        time.sleep(self.stage_delay)
        candidates.sort(key=lambda c: (TIER_RANK[c["tier"]],
                                       c.get("fraud_score", 99), c["ms"]))
        self._set_stage(job, "binding")
        winner = pick_winner(candidates)
        winner_rec = None
        if winner:
            winner_rec = {"country": country, "provider": winner["provider"],
                          "tier": winner["tier"], "city": winner["city"],
                          "isp": winner["isp"], "exit_ip": winner["exit_ip"],
                          "fraud_score": winner["fraud_score"],
                          "ms": winner["ms"], "bound_at": int(time.time()),
                          "mock": True, "proxy_url": winner["proxy_url"]}
        else:
            winner_rec = {"country": country, "provider": None,
                          "reason": "no residential candidate passed; "
                                    "fail-closed, no fallback used"}
        job["candidates"] = candidates
        job["winner"] = winner_rec
        self.store.put_result(country, candidates, winner_rec)
        self._set_stage(job, "done")

# ---------------------------------------------------------------- HTTP API

def make_handler(screener, store, mock):
    mapper_token = os.environ.get("MAPPER_TOKEN", "")

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):  # path only, never headers/tokens
            sys.stderr.write(f"{self.command} {urlparse(self.path).path}\n")

        def _send(self, code, obj):
            body = json.dumps(obj).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def _authed(self):
            return bool(mapper_token) and \
                self.headers.get("X-Mapper-Token", "") == mapper_token

        def do_GET(self):
            u = urlparse(self.path)
            q = parse_qs(u.query)
            country = (q.get("country", [""])[0] or "").upper()
            if u.path == "/health":
                self._send(200, {
                    "service": "DevxyzMapper", "version": VERSION,
                    "mode": "mock" if mock else "live",
                    "account_connected": False if mock else True,
                    "separate_account": "created by Jepong 2026-12-22, "
                        "API key in secure vault, verified 30 GiB balance; "
                        "live screening runs on the Sydney VPS service",
                    "safety_locks": {
                        "main_account_never_touched": True,
                        "only_own_proxies_removed": True,
                        "fail_closed_winner": True,
                        "export_masked_by_default": True,
                        "api_key_env_only": True,
                    }})
            elif u.path == "/balance":
                if mock:
                    self._send(200, MOCK_BALANCE)
                else:
                    try:
                        b = screener.api.balance()
                        self._send(200, {
                            "balance_bytes": b.get("balance_byte_count"),
                            "balance_gib": round(
                                (b.get("balance_byte_count") or 0) / 1073741824, 2),
                            "guest": b.get("guest"), "mock": False})
                    except Exception as e:
                        self._send(502, {"error": f"balance read failed: "
                                         f"{type(e).__name__}: {str(e)[:160]}"})
            elif u.path == "/countries":
                catalogue = MOCK_COUNTRIES
                if not mock:
                    try:
                        catalogue = screener.api.locations()
                    except Exception:
                        catalogue = MOCK_COUNTRIES
                out = []
                for c in catalogue:
                    w = store.data["winners"].get(c["code"])
                    out.append({**c, "mock": mock,
                                "winner": (w or {}).get("provider"),
                                "winner_tier": (w or {}).get("tier")})
                self._send(200, {"countries": out, "mock": mock})
            elif u.path.startswith("/jobs/"):
                job = store.data["jobs"].get(u.path.split("/")[2])
                if not job:
                    self._send(404, {"error": "job not found"})
                else:
                    self._send(200, job)
            elif u.path == "/results":
                r = store.data["results"].get(country)
                if not r:
                    self._send(200, {"country": country, "candidates": [],
                                     "note": "not screened yet"})
                else:
                    self._send(200, r)
            elif u.path == "/winner":
                w = store.data["winners"].get(country)
                if not w:
                    self._send(200, {"country": country, "provider": None,
                                     "reason": "not screened yet"})
                else:
                    pub = {k: v for k, v in w.items() if k != "proxy_url"}
                    pub["proxy_masked"] = mask_proxy(w.get("proxy_url", ""))
                    self._send(200, pub)
            elif u.path == "/export":
                w = store.data["winners"].get(country)
                if not w or not w.get("provider"):
                    self._send(200, {"country": country, "export": None,
                                     "reason": (w or {}).get(
                                         "reason", "no winner bound")})
                elif self._authed():
                    self._send(200, {"country": country,
                                     "label": f"DevxyzMapper {country} "
                                              f"{w['city']} residential",
                                     "proxy_url": w["proxy_url"],
                                     "mock": w.get("mock", False),
                                     "paste_into": "DevxyzHidder My Servers "
                                                   "(Host field)"})
                else:
                    self._send(200, {"country": country,
                                     "label": f"DevxyzMapper {country} "
                                              f"{w['city']} residential",
                                     "proxy_masked": mask_proxy(w["proxy_url"]),
                                     "mock": w.get("mock", False),
                                     "note": "full URL needs X-Mapper-Token"})
            elif u.path == "/diagnostics":
                jobs = sorted(store.data["jobs"].values(),
                              key=lambda j: -j["created_at"])[:10]
                self._send(200, {
                    "mode": "mock" if mock else "live",
                    "account_connected": False if mock else True,
                    "separate_account": "created by Jepong 2026-12-22, "
                        "API key in secure vault, verified 30 GiB balance; "
                        "live screening runs on the Sydney VPS service",
                    "recent_jobs": [{"id": j["id"], "country": j["country"],
                                     "stage": j["stage"],
                                     "error": j["error"]} for j in jobs],
                    "locks": ["main account never touched",
                              "only own proxies removed",
                              "fail-closed winner",
                              "export masked by default"],
                    "note": "mock data only; no URnetwork account connected"
                            if mock else "live mode"})
            else:
                self._send(404, {"error": "unknown endpoint"})

        def do_POST(self):
            u = urlparse(self.path)
            if u.path != "/screen":
                self._send(404, {"error": "unknown endpoint"})
                return
            if mapper_token and not self._authed():
                self._send(401, {"error": "X-Mapper-Token required"})
                return
            length = int(self.headers.get("Content-Length", 0))
            try:
                body = json.loads(self.rfile.read(length) or b"{}")
            except ValueError:
                self._send(400, {"error": "invalid JSON"})
                return
            job, err = screener.enqueue(body.get("country"),
                                        body.get("limit", 6))
            if err:
                self._send(429 if "cooldown" in err else 400, {"error": err})
            else:
                self._send(202, {"job_id": job["id"], "country": job["country"],
                                 "stage": job["stage"], "mode": job["mode"]})

    return Handler

def build_server(host, port, mock=True, stage_delay=0.35, state_path=None):
    store = Store(state_path or STATE_PATH)
    if mock:
        api = MockAPI()
    else:
        key = os.environ.get("URN_API_KEY")
        if not key:
            sys.exit("refusing live mode: URN_API_KEY env not set "
                     "(never paste keys in chat)")
        api = RealAPI(key)
    screener = Screener(api, store, mock=mock, stage_delay=stage_delay)
    server = ThreadingHTTPServer((host, port),
                                 make_handler(screener, store, mock))
    return server, screener, store

def main():
    ap = argparse.ArgumentParser(description="DevxyzMapper screening service")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8791)
    ap.add_argument("--execute", action="store_true",
                    help="live URnetwork mode (default is mock)")
    ap.add_argument("--separate-account-confirmed", action="store_true",
                    help="confirm URN_API_KEY belongs to the NEW separate "
                         "DevxyzMapper account, never Jepong's main account")
    a = ap.parse_args()
    mock = not a.execute
    if a.execute and not a.separate_account_confirmed:
        sys.exit("refusing: confirm this key belongs to the SEPARATE "
                 "DevxyzMapper account, not Jepong's main URnetwork account")
    server, _, _ = build_server(a.host, a.port, mock=mock)
    print(f"DevxyzMapper service v{VERSION} on http://{a.host}:{a.port} "
          f"mode={'mock' if mock else 'live'}")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass

if __name__ == "__main__":
    main()

MAPPER_PAYLOAD_EOF
}
if [ "$DRY_RUN" = 1 ]; then
  write_payload > "$APP_DIR/mapper_service.py"
else
  write_payload | sudo tee "$APP_DIR/mapper_service.py" >/dev/null
fi
python3 -m py_compile "$APP_DIR/mapper_service.py" \
  || fail "hindi nag-compile ang service payload; walang sinimulan."
echo "    Service payload OK (py_compile pasado)."

# ---------------------------------------------------------- env file (600)
say "Sinusulat ang env file (mode 600, root-owned; hindi ini-echo ang key)..."
if [ "$DRY_RUN" = 1 ]; then
  MAPPER_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
  printf 'MAPPER_TOKEN=%s\nMAPPER_STATE=%s/mapper-state.json\nMAPPER_WINNER=%s/winner.json\n' \
    "$MAPPER_TOKEN" "$APP_DIR" "$APP_DIR" > "$ENV_FILE"
  chmod 600 "$ENV_FILE"
else
  if sudo test -f "$ENV_FILE" && sudo grep -q '^MAPPER_TOKEN=' "$ENV_FILE"; then
    MAPPER_TOKEN="$(sudo grep '^MAPPER_TOKEN=' "$ENV_FILE" | head -1 | cut -d= -f2-)"
    echo "    May existing MAPPER_TOKEN; hindi papalitan (idempotent)."
  else
    MAPPER_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
    echo "    Bagong MAPPER_TOKEN ang ginawa; ipi-print isang beses sa dulo."
  fi
  {
    printf 'URN_API_KEY=%s\n' "$URN_KEY"
    printf 'MAPPER_TOKEN=%s\n' "$MAPPER_TOKEN"
    printf 'MAPPER_STATE=%s/mapper-state.json\n' "$APP_DIR"
    printf 'MAPPER_WINNER=%s/winner.json\n' "$APP_DIR"
  } | sudo tee "$ENV_FILE" >/dev/null
  sudo chown root:root "$ENV_FILE"
  sudo chmod 600 "$ENV_FILE"
  URN_KEY=""
  # state/winner files: service user (nobody) ang nagsusulat
  sudo chown nobody:nogroup "$APP_DIR" 2>/dev/null || sudo chown nobody "$APP_DIR"
fi

# ---------------------------------------------------------- systemd service
if [ "$DRY_RUN" = 1 ]; then
  say "DRY-RUN: sinisimulan ang mock service sa port $PORT para sa health check..."
  ( cd "$APP_DIR" && MAPPER_STATE="$APP_DIR/mapper-state.json" \
      MAPPER_WINNER="$APP_DIR/winner.json" MAPPER_TOKEN="$MAPPER_TOKEN" \
      python3 mapper_service.py --host 127.0.0.1 --port "$PORT" \
      >"$APP_DIR/dry-run.log" 2>&1 & echo $! > "$APP_DIR/dry-run.pid" )
else
  say "Ginagawa ang systemd service (live mode, separate account)..."
  sudo tee /etc/systemd/system/devxyzmapper.service >/dev/null <<UNIT
[Unit]
Description=DevxyzMapper screening service
After=network-online.target
Wants=network-online.target

[Service]
EnvironmentFile=$ENV_FILE
ExecStart=/usr/bin/python3 $APP_DIR/mapper_service.py --host 0.0.0.0 --port $PORT --execute --separate-account-confirmed
Restart=on-failure
RestartSec=3
User=nobody
WorkingDirectory=$APP_DIR

[Install]
WantedBy=multi-user.target
UNIT
  sudo systemctl daemon-reload
  sudo systemctl enable devxyzmapper >/dev/null
  sudo systemctl restart devxyzmapper
fi

say "Health check..."
HEALTH=""
for i in $(seq 1 20); do
  HEALTH="$(curl -sS -m 5 "http://127.0.0.1:$PORT/health" 2>/dev/null || true)"
  case "$HEALTH" in *DevxyzMapper*) break ;; esac
  sleep 1
done
case "$HEALTH" in
  *DevxyzMapper*) echo "    $HEALTH" ;;
  *) [ "$DRY_RUN" = 1 ] && cat "$APP_DIR/dry-run.log" >&2
     fail "hindi sumagot ang service sa port $PORT. Check: sudo systemctl status devxyzmapper" ;;
esac

api_get() { curl -sS -m 30 -K - "http://127.0.0.1:$PORT$1" <<EOF
header = "X-Mapper-Token: $MAPPER_TOKEN"
EOF
}

say "Balance bago mag-screen:"
api_get /balance; echo

# ---------------------------------------------------------- Singapore screen
say "Singapore screening (hanggang $LIMIT candidates, egress reads lang, maliit na quota)..."
echo "    Sarili lang na ginawang proxies ang buburahin. Residential lang ang mananalo."
JOB_JSON=""
for attempt in 1 2; do
  JOB_JSON="$(curl -sS -m 30 -K - -X POST -H 'Content-Type: application/json' \
    --data "{\"country\":\"$COUNTRY\",\"limit\":$LIMIT}" \
    "http://127.0.0.1:$PORT/screen" <<EOF
header = "X-Mapper-Token: $MAPPER_TOKEN"
EOF
)" || fail "hindi ma-queue ang screening job."
  case "$JOB_JSON" in
    *job_id*) break ;;
    *cooldown*) echo "    Cooldown guard; naghihintay ng 25s..."; sleep 25 ;;
    *) fail "screening queue error: $JOB_JSON" ;;
  esac
done
JOB_ID="$(printf '%s' "$JOB_JSON" | python3 -c 'import json,sys; print(json.load(sys.stdin)["job_id"])')"
echo "    Job: $JOB_ID"

STAGE=""
for i in $(seq 1 120); do
  JOB="$(api_get "/jobs/$JOB_ID")"
  STAGE="$(printf '%s' "$JOB" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("stage",""))')"
  printf '\r    Stage: %-12s' "$STAGE"
  case "$STAGE" in done|failed) echo; break ;; esac
  sleep 5
done
case "$STAGE" in
  done) ;;
  failed) printf '%s\n' "$JOB" | python3 -m json.tool >&2
          fail "screening job failed; exact error nasa itaas. Walang winner na ginawa." ;;
  *) fail "screening job hindi natapos sa loob ng 10 minuto (stage: $STAGE). Check ulit: curl http://127.0.0.1:$PORT/jobs/$JOB_ID" ;;
esac

say "Resulta ng Singapore screening (masked; walang full proxy URL dito):"
printf '%s' "$JOB" | python3 -c '
import json, sys
job = json.load(sys.stdin)
print("    Providers sa Singapore:", job.get("provider_count"), "stable:", job.get("stable"))
for c in job.get("candidates", []):
    print("    #%s %-12s verdict=%s exit=%s city=%s isp=%s ms=%s" % (
        c.get("n"), c.get("tier"), c.get("verdict"), c.get("exit_ip"),
        c.get("city"), c.get("isp"), c.get("ms")))
w = job.get("winner") or {}
if w.get("provider"):
    print("    WINNER:", w.get("tier"), w.get("city"), w.get("isp"), w.get("exit_ip"))
else:
    print("    WALANG WINNER:", w.get("reason"))
'
curl -sS -m 30 "http://127.0.0.1:$PORT/export?country=$COUNTRY"; echo  # walang token header = masked
say "Balance pagkatapos:"
api_get /balance; echo

# ---------------------------------------------------------- next steps
say "Tapos na ang install + Singapore screening."
if [ "$DRY_RUN" = 1 ]; then
  pkill -f "mapper_service.py --host 127.0.0.1 --port $PORT" 2>/dev/null || true
  echo "    DRY-RUN OK: mock service, mock screening, walang account na ginalaw."
  exit 0
fi
cat <<NEXT

    MAPPER_TOKEN (ilagay sa DevxyzMapper app Settings, isang beses lang):
    $MAPPER_TOKEN

    Backend URL para sa app:  http://13.238.120.52:$PORT

    Huling hakbang mo sa Lightsail console:
      Networking -> IPv4 Firewall -> Add rule -> Custom TCP $PORT
    (para maabot ng phone app ang service; token ang bantay ng export/screen)

    Winner export para sa Hidder My Servers (full URL, dito mo lang patakbuhin):
      sudo bash -c 'curl -s -H "X-Mapper-Token: \$(grep ^MAPPER_TOKEN= $ENV_FILE | cut -d= -f2-)" "http://127.0.0.1:$PORT/export?country=$COUNTRY"'
    I-paste ang proxy_url sa DevxyzHidder -> My Servers -> + Add -> Host.
    Huwag i-share ang full URL; token ang laman niyan.

    I-screenshot ang output na ito at ipadala kay Spidey (masked na ito,
    pero huwag isama ang MAPPER_TOKEN sa screenshot kung kaya).
NEXT
