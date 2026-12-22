#!/usr/bin/env python3
"""Mirror of Logic.kt pure rules (no JDK in build VM to run Kotlin).
Same tables as MapperLogic; static_checks asserts the Kotlin source
carries these rules. Phone run remains the real proof."""
import sys

def grade(cc, target, hosting, proxy, mobile):
    if cc is None:
        return "unknown"
    if cc.lower() != target.lower():
        return "unknown"
    if hosting or proxy:
        return "datacenter"
    if mobile:
        return "carrier"
    if hosting is False and proxy is False and mobile is False:
        return "residential"
    return "unknown"

def pick_winner(cands):
    clean = [c for c in cands if c["tier"] == "residential" and c["stable"]]
    if not clean:
        return None
    return min(clean, key=lambda c: c["ms"])

def mask_proxy(url):
    if not url or "@" not in url:
        return url or ""
    scheme, rest = url.split("://", 1) if "://" in url else ("https", url)
    cred, host = rest.rsplit("@", 1)
    shown = cred[:3] if len(cred) > 3 else ""
    return f"{scheme}://{shown}••••••@{host}"

def valid_key(k):
    k = k.strip()
    return k.startswith("urn_") and len(k) >= 20 and not any(
        ch.isspace() for ch in k)

def may_remove(cid, created):
    return bool(cid) and cid in created

fails = []
def check(name, cond):
    print(("PASS " if cond else "FAIL ") + name)
    if not cond:
        fails.append(name)

check("grade residential", grade("SG", "SG", False, False, False) == "residential")
check("grade datacenter hosting", grade("SG", "SG", True, False, False) == "datacenter")
check("grade datacenter proxy", grade("SG", "SG", False, True, False) == "datacenter")
check("grade carrier mobile", grade("SG", "SG", False, False, True) == "carrier")
check("grade wrong country unknown", grade("HK", "SG", False, False, False) == "unknown")
check("grade unmeasured unknown", grade(None, "SG", None, None, None) == "unknown")
check("grade partial fields unknown", grade("SG", "SG", False, None, False) == "unknown")
check("winner residential only", pick_winner([
    {"tier": "carrier", "stable": True, "ms": 10},
    {"tier": "residential", "stable": True, "ms": 90}])["ms"] == 90)
check("winner unstable residential rejected", pick_winner([
    {"tier": "residential", "stable": False, "ms": 10}]) is None)
check("winner none fail-closed", pick_winner([
    {"tier": "datacenter", "stable": True, "ms": 5}]) is None)
check("winner fastest residential", pick_winner([
    {"tier": "residential", "stable": True, "ms": 90},
    {"tier": "residential", "stable": True, "ms": 40}])["ms"] == 40)
check("mask proxy", mask_proxy("https://abcdef@host.example:443")
      == "https://abc••••••@host.example:443")
check("mask empty", mask_proxy("") == "")
check("valid key shape", valid_key("urn_" + "A" * 24))
check("invalid key no prefix", not valid_key("A" * 28))
check("invalid key short", not valid_key("urn_short"))
check("invalid key spaces", not valid_key("urn_" + "A" * 20 + " x"))
check("may remove own", may_remove("id1", {"id1", "id2"}))
check("may not remove foreign", not may_remove("foreign", {"id1"}))
check("may not remove empty", not may_remove("", {"id1"}))

# v1.2.0 browser pure logic mirror
import re
from urllib.parse import quote_plus, urlparse

def normalize_address(inp):
    s = inp.strip()
    if not s:
        return "about:blank"
    if s.startswith(("http://", "https://", "about:")):
        return s
    host_like = " " not in s and ("." in s or s.startswith("localhost"))
    if host_like:
        local = s.startswith("localhost") or bool(
            re.fullmatch(r"\d{1,3}(\.\d{1,3}){3}", s.split(":")[0]))
        return ("http://" if local else "https://") + s
    return "https://www.google.com/search?q=" + quote_plus(s)

def route_label(demo, country, tier, applied, mode):
    if demo:
        return "Demo \u2022 Direct"
    if mode == "direct":
        return "Direct"
    if country and applied:
        return f"Winner {country} \u2022 {tier or 'unknown'}"
    if country:
        return "Direct \u2022 winner hindi naka-apply"
    return "Direct \u2022 walang winner"

def may_record(incognito, url):
    return not incognito and url.startswith(("http://", "https://"))

def parse_winner(url):
    if not url:
        return None
    u = urlparse(url)
    token = (u.username or "").split(":")[0]
    if not token or not u.hostname:
        return None
    return (u.hostname, u.port or 443, token)

check("address bare domain https",
      normalize_address("example.com") == "https://example.com")
check("address full url kept",
      normalize_address("https://x.dev/a") == "https://x.dev/a")
check("address query search",
      normalize_address("singapore vpn").startswith(
          "https://www.google.com/search?q="))
check("address localhost http",
      normalize_address("localhost:8791") == "http://localhost:8791")
check("address ip http",
      normalize_address("13.238.120.52:8791")
      == "http://13.238.120.52:8791")
check("address empty blank", normalize_address("  ") == "about:blank")
check("route demo direct",
      route_label(True, "SG", "residential", True, "winner")
      == "Demo \u2022 Direct")
check("route winner applied",
      route_label(False, "SG", "residential", True, "winner")
      == "Winner SG \u2022 residential")
check("route winner not applied honest",
      "hindi naka-apply" in route_label(
          False, "SG", "residential", False, "winner"))
check("route direct chosen",
      route_label(False, "SG", "residential", True, "direct")
      == "Direct")
check("route no winner direct",
      route_label(False, None, None, False, "winner")
      .startswith("Direct"))
check("history normal recorded",
      may_record(False, "https://example.com"))
check("history incognito never",
      not may_record(True, "https://example.com"))
check("history about never", not may_record(False, "about:blank"))
check("parse winner proxy",
      parse_winner("https://tok123@proxy.example:8443")
      == ("proxy.example", 8443, "tok123"))
check("parse winner malformed", parse_winner("https://example.com") is None)
check("parse winner empty", parse_winner("") is None)

TOTAL = 37
print(f"\n{TOTAL - len(fails)} passed, {len(fails)} failed")
sys.exit(1 if fails else 0)
