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
import sys
import threading
import time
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
    """URnetwork API client. Constructed ONLY in execute mode.
    Provider enumeration/probe wiring is the next step after the auth-code
    handoff; until then screen() refuses rather than guessing endpoints."""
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
        return r["client_id"]

    def remove_proxy(self, proxy_id):
        return self._call("/network/remove-client", {"client_id": proxy_id})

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
            self.data["winners"][country] = winner
            self.save()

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
        if country not in {c["code"] for c in MOCK_COUNTRIES} and self.mock:
            return None, f"unknown country {country!r} in mock catalogue"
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

    def _run(self, job):
        country, limit = job["country"], job["limit"]
        created = []  # only ids WE created; the only ids ever removed
        candidates = []
        self._set_stage(job, "enumerating")
        time.sleep(self.stage_delay)
        if not self.mock:
            raise RuntimeError(
                "live provider enumeration/probe not wired yet; "
                "auth-code handoff pending (no account connected)")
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
                        "service live screening not run yet",
                    "safety_locks": {
                        "main_account_never_touched": True,
                        "only_own_proxies_removed": True,
                        "fail_closed_winner": True,
                        "export_masked_by_default": True,
                        "api_key_env_only": True,
                    }})
            elif u.path == "/balance":
                self._send(200, MOCK_BALANCE if mock else
                           {"note": "live balance read not exposed yet"})
            elif u.path == "/countries":
                out = []
                for c in MOCK_COUNTRIES:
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
                        "service live screening not run yet",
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
