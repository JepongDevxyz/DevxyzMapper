# DevxyzMapper v1.4.0

Separate app (not inside DevxyzHidder) for free-home-line style
residential line mapping: **hanap → grade → bind**. Mapper finds and
grades the line; the winner config shows directly on the Winner
screen for copy-paste, and one tap uses it to browse immediately.

Built 2026-12-22. v1.2.0 pushed to JepongDevxyz/DevxyzMapper
(commit 882ef06, CI green). v1.3.0 (demo removed) and v1.4.0 are local until Jepong's pasado
on the preview + her push word.

## v1.4.0 — winner config diretso, copy-paste, use agad

Jepong's order 2026-12-22: "Wag na export lalabas lang config niya
tapos copy paste na lang tapos pwede use it agad agad to browse."

- **Export removed entirely** from the app: no export buttons, no
  export text generation, no Hidder/My Servers export wording
  (static checks assert zero "export" in the Android sources).
- **Winner config on screen**: the full winner config (label,
  proxy URL, exit/tier) is visible directly on the Winner screen
  in a selectable monospace field — long-press/select-all copy
  works, plus a **Copy config** button with toast. On-device
  only, never logged.
- **Use agad mag-browse**: one tap sets the winner route and
  opens the Browse tab immediately via the winner proxy; the
  pill stays honest (Winner only after the platform confirms
  the override, else the exact Direct reason). Disabled with an
  honest empty state when there is no winner yet.

## v1.3.0 — totoong data lang, walang demo

Jepong's order 2026-12-22: "Lagyan mo na ng totoo wag na demo."

- **Demo mode removed entirely**: no toggle, no demo
  countries/candidates/winner, no DEMO labels or pills, no fake
  IPs/hosts anywhere in the Android sources (static checks assert
  `demo` appears zero times in the app code).
- **No key saved** -> Map/Screen/Winner show an honest
  "Wala pang separate-account key" prompt card to Settings;
  countries list is an honest empty state, nothing invented.
- **Key saved** -> real balance + real provider countries from the
  user's own separate URnetwork account (auto-refresh once on Map,
  manual Refresh anytime; Test key also stores the real list).
- **No winner yet** -> honest empty state; winner appears only
  after a real screening binds a Residential + stable exit.
- **Browser**: Direct labelled `Direct` / `Direct - walang winner`;
  `Winner SG - Residential` only after a real winner exists and
  the platform confirms the proxy override. Never "Protected".
- Screening is live-only behind the explicit Start tap
  (country + candidate count on the button). All v1.2.0 browser
  features and v1.1.0 phone-only screening are unchanged.
- The optional Sydney `service/` keeps a mock mode purely as a
  backend test harness (renamed demo->mock); it is not in the app
  and never feeds the app data.

## v1.2.0 — Chrome-like browser, diretso browse ang users

Jepong's order 2026-12-22: "Lagyan mo rin ng browser katulad sa
Chrome para diretso na mag browse ang users."

- **Browse tab** (`Browser.kt`, WebView): address/search bar (URL or
  search query), back/forward/reload/stop, progress bar, page title,
  multiple tabs with switcher + close, history (list/open/delete/
  clear), bookmarks (star add/remove, list/open/delete/clear),
  desktop/mobile UA toggle, incognito tab (no history/bookmarks;
  cache/history/form data + session cookies cleared on close),
  downloads to the phone Downloads folder with notification,
  find-in-page, share/copy URL. Theme tokens light+dark,
  Lucide-style icons, no alert/confirm dialogs.
- **Proxy routing:** live mode + stored winner -> browser traffic
  goes through the winner HTTPS proxy via AndroidX WebKit
  `ProxyController` (the app's only dependency,
  `androidx.webkit:webkit:1.11.0`); proxy auth token answered only
  to the winner proxy host. Route toggle Winner/Direct in the
  browser menu. Winner screen has a "Browse via winner" button.
- **Honest pill:** always the real route — `Direct`, `Direct • walang winner`,
  `Direct • winner hindi naka-apply`, or
  `Winner SG • Residential`. Never "Protected". The winner label
  appears only after the platform confirms the proxy override.
  If the device WebView does not support proxy override, the exact
  reason lands in Diagnostics and browsing stays labelled Direct.
- **Exit IP check** in the browser menu measures the current route
  (winner exit via the proxy probe, or Direct via ipify) and shows
  the measured IP or the exact failure.
- **Per-user:** every user enters their OWN separate URnetwork
  account key in Settings (existing encrypted store); the winner
  is per-device. No shared key, no built-in proxy credentials.
- (v1.2.0 had a labelled demo mode; removed in v1.3.0 — see above.)
- Limits: WebView proxy override support varies by device/WebView
  version; live winner routing is **unproven** until Jepong's Honor
  test with a real winner. Incognito session-cookie clearing is
  app-global in Android WebView (stated in-app). Website file
  upload is not supported yet. A dead winner exit makes winner
  browsing fail visibly — re-screen, or switch route to Direct.

## v1.1.0 — phone-only screening (primary path)

Pivot 2026-12-22: browser-terminal execution on Sydney was refused
and Spidey's VM egress (`other_tcp` Deny) blocks exit probing, so
screening now runs **inside the app on Jepong's Honor** — no VPS
paste needed.

- Settings: separate-account API key entry, stored AES-GCM
  encrypted via Android Keystore, masked, clear-key button,
  in-app warning to never use the main account. Test key + balance.
- In-app engine (`Screening.kt`, HttpURLConnection, zero deps):
  provider-locations → find-providers2 → auth-client per provider →
  exit probe through the created HTTPS proxy (CONNECT + TLS,
  auth_token as proxy username) to api.ipify.org, 3 reads → grade
  via ip-api `hosting/proxy/mobile` → fail-closed Residential +
  stable winner kept alive, all other own proxies removed.
  13s create spacing, max 8 candidates, progress stages + cancel,
  exact Diagnostics reasons, balance before/after.
- Winner proxy URL stored encrypted on-device, masked until the
  Config on screen; copy-paste or Use agad.
- (v1.1.0 demo default removed in v1.3.0; live screening needs
  key saved + explicit Start tap showing country/count.)
- Sydney service (`service/`, `deploy/`) is now an **optional**
  backend, not required.
- Honest limit: live in-app screening is **unproven** until Jepong's
  Honor run with her separate-account key. The phone network is the
  probe path; carrier/WiFi egress quality affects reads.

## Account status (verified 2026-12-22)

- Jepong created a **new separate URnetwork account** for DevxyzMapper
  and connected its API key via secure vault (`custom.urnetwork`,
  bearer, `api.bringyour.com`). No key in code, chat, or files.
- Verified reads: `GET /account/api-keys` 200;
  `GET /subscription/balance` 200, **30 GiB** (32212254720 bytes),
  `guest=false`; `GET /network/provider-locations` 200,
  **83 locations** (`location_id, country, country_code,
  provider_count, stable, strong_privacy`).
- Connector doc/helper: `~/workspace/custom-connectors/custom.urnetwork/`
  (`bin/urnetwork.py verify|locations`, redacts secrets).
- **Her main URnetwork account / Hong Kong proxy must never be touched.**
  Only the separate account is ever used, and only proxies this tooling
  created are ever removed.

## Architecture

```
Honor phone                     Screening service (Python stdlib)
┌──────────────────┐   HTTP     ┌───────────────────────────────┐
│ DevxyzMapper app │ ─────────► │ mapper_service.py             │
│ Map / Country    │   JSON     │ queue → create → probe →      │
│ Screening stages │            │ grade → bind (fail-closed)    │
│ Winner config    │            │ state: mapper-state.json 600  │
│ Settings / Diag  │            └──────────────┬────────────────┘
└──────────────────┘                           │ URnetwork API
        │ copy proxy                           ▼ (separate account)
        ▼                              residential exits
DevxyzHidder My Servers
```

- `service/mapper_service.py` — HTTP JSON API: `/health`,
  `/countries`, `/balance`, `POST /screen`, `/jobs/<id>`, `/results`,
  `/winner`, `/export` (masked; full URL only with `X-Mapper-Token`),
  `/diagnostics`. Mock mode is the default; live mode needs
  `--execute --separate-account-confirmed` + `URN_API_KEY` env.
  Grading Residential/Carrier/Datacenter/Unknown; unmeasured = Unknown.
  Winner is fail-closed: Residential only, speed ranks inside the tier.
  Job cooldown + candidate cap protect the 30 GiB/day allowance.
- `android/` — native Kotlin, `com.jepongdevxyz.devxyzmapper`,
  v1.3.0/code 4, one dependency (androidx.webkit for
  WebView proxy override), theme tokens
  (light+dark), Lucide-style stroke icons, real data only —
  unmeasured states are honest prompts/empty states, never
  invented data or Connected/Available claims.
- `.github/workflows/android.yml` — CI APK build (live in the
  repo since v1.2.0), artifact `DevxyzMapper-v1.3.0-debug`.
- `preview/preview.html` + `preview.png` — phone-width design
  preview/mockup (not a real app screenshot; no emulator in this VM).

## Honest limits

- **Jepong's phone cannot reach Spidey's computer (this VM) directly.**
  The service running here is for building/testing and for Spidey-run
  screening. For the app to drive screening live from her phone, one
  of these must happen:
  1. **Recommended: service on her Sydney VPS** (13.238.120.52) —
     always on, phone reaches it, one-paste deploy in
     `service/deploy-sydney.sh` (documented, not run; she pastes it
     in the Lightsail terminal, opens TCP 8791, puts the printed
     mapper token in the app once). Live mode then needs the
     URnetwork key in `/opt/devxyzmapper/env` (600) — a separate,
     explicit step she approves; the vault key is not copied anywhere
     without her say-so.
  2. **Results sync** — Spidey runs screening here on her go-ahead
     (country + count named first) and publishes results the app
     reads. Simpler, but not live from the phone and depends on
     Spidey's sessions.
- Live proxy creation/probing/grading is **untested** — only the
  verify/locations/balance reads are proven. First screening run
  needs Jepong's go-ahead naming country and candidate count, after
  preview pasado. Keep speed tests small (30 GiB/day).
- One free account = one live exit for account traffic; volunteer
  exits die when the peer disconnects. No residential grade is
  promised before probing; a bound winner can die and needs re-screen.
- APK not built yet: local Gradle is broken in this VM. CI workflow
  is ready; build happens after her push word + workflow web commit.
  Her Honor phone test is the final gate, screenshot/pasado before
  any download link, link with expiry when delivered.

## Tests

- `service/test_service.py` — 22 tests: grading table, fail-closed
  winner, faster-lower-tier never wins, foreign-proxy safety,
  queue lifecycle, export masking + token reveal, cooldown guard,
  state persistence mode 600 with no token, live-shape countries/balance.
- `tests/static_checks.py` — 82 checks: package/version/manifest,
  no secret literals, Keystore AES-GCM, masked key, separate-account
  warning, only-own removal, no list-and-delete, fail-closed,
  13s spacing, cap 8, CONNECT probe, zero demo remnants in android
  sources, honest key/empty states, brace balance.
- `tests/logic_mirror_test.py` — 37 checks mirroring `Logic.kt`
  pure rules (grading, fail-closed winner, masking, key shape,
  may-remove, address normalize, honest route label, incognito
  history rule, winner proxy parse). No JDK in this VM, so Kotlin itself is not compiled
  here; CI + her Honor run are the compile/live proof.

## Exact next steps

1. Jepong reviews `preview/preview.png` → pasado or corrections.
2. On pasado: her push word → repo + workflow web commit → CI APK →
   screenshot → link with expiry → her Honor phone test.
3. First live screening on her Honor: enter separate-account key in
   Settings (new key — the chat-pasted one must be revoked),
   Start live screening Singapore 8 → winner exported to
   Hidder My Servers → whoer/phone proof.
4. Sydney backend optional only; no paste required for phone-only.
5. Browser proof on her Honor: Direct browse labelled; live
   winner browse with pill `Winner SG • Residential` + exit IP
   check matching the winner exit; incognito/history/bookmarks/
   tabs/downloads checked on-device.
