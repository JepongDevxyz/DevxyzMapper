#!/usr/bin/env python3
"""DevxyzMapper service mock test suite. No network beyond localhost,
no credentials, no real URnetwork calls."""
import json
import os
import sys
import tempfile
import threading
import time
import unittest
import urllib.request
import urllib.error

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import mapper_service as svc


class GradingTests(unittest.TestCase):
    def test_residential(self):
        tier, _ = svc.grade({"hosting": False, "proxy": False},
                            {"fraud_score": 3, "is_residential": True})
        self.assertEqual(tier, "residential")

    def test_datacenter_hosting_flag(self):
        tier, reasons = svc.grade({"hosting": True, "proxy": False},
                                  {"fraud_score": 3, "is_residential": True})
        self.assertEqual(tier, "datacenter")
        self.assertIn("hosting", reasons[0])

    def test_datacenter_high_fraud(self):
        tier, _ = svc.grade({"hosting": False, "proxy": False},
                            {"fraud_score": 80, "is_residential": True})
        self.assertEqual(tier, "datacenter")

    def test_carrier(self):
        tier, _ = svc.grade({"hosting": False, "proxy": False},
                            {"fraud_score": 10, "is_residential": False})
        self.assertEqual(tier, "carrier")

    def test_unknown_when_unmeasured(self):
        self.assertEqual(svc.grade(None, None)[0], "unknown")
        self.assertEqual(svc.grade({"hosting": False}, {})[0], "unknown")

    def test_mask_proxy(self):
        masked = svc.mask_proxy("https://secrettoken123@sg.example:443")
        self.assertNotIn("secrettoken123", masked)
        self.assertIn("sg.example:443", masked)
        self.assertTrue(masked.startswith("https://sec"))


class WinnerTests(unittest.TestCase):
    def test_fail_closed_no_residential(self):
        cands = [{"provider": "a", "tier": "carrier", "fraud_score": 1, "ms": 10},
                 {"provider": "b", "tier": "datacenter", "fraud_score": 1, "ms": 5}]
        self.assertIsNone(svc.pick_winner(cands))

    def test_faster_lower_tier_never_wins(self):
        cands = [{"provider": "fast-dc", "tier": "datacenter",
                  "fraud_score": 1, "ms": 5},
                 {"provider": "slow-resi", "tier": "residential",
                  "fraud_score": 9, "ms": 300}]
        self.assertEqual(svc.pick_winner(cands)["provider"], "slow-resi")

    def test_best_residential_by_score_then_ms(self):
        cands = [{"provider": "x", "tier": "residential",
                  "fraud_score": 9, "ms": 50},
                 {"provider": "y", "tier": "residential",
                  "fraud_score": 3, "ms": 200}]
        self.assertEqual(svc.pick_winner(cands)["provider"], "y")


class ForeignProxySafetyTests(unittest.TestCase):
    def test_screening_never_removes_foreign(self):
        with tempfile.TemporaryDirectory() as d:
            store = svc.Store(os.path.join(d, "state.json"))
            api = svc.MockAPI()
            scr = svc.Screener(api, store, mock=True, stage_delay=0.01)
            scr.last_job_at = 0
            job, err = scr.enqueue("SG", 4)
            self.assertIsNone(err)
            deadline = time.time() + 10
            while time.time() < deadline:
                if store.data["jobs"][job["id"]]["stage"] in ("done", "failed"):
                    break
                time.sleep(0.05)
            done = store.data["jobs"][job["id"]]
            self.assertEqual(done["stage"], "done", done.get("error"))
            self.assertEqual(api.foreign, ["FOREIGN-EXISTING-PROXY"])
            self.assertEqual(len(api.removed), 4)
            self.assertTrue(all(r.startswith("own-") for r in api.removed))

    def test_mock_api_refuses_foreign_removal(self):
        api = svc.MockAPI()
        with self.assertRaises(AssertionError):
            api.remove_proxy("FOREIGN-EXISTING-PROXY")


class HttpApiTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        os.environ["MAPPER_TOKEN"] = "test-mapper-token"
        cls.state = os.path.join(cls.tmp.name, "state.json")
        cls.server, cls.screener, cls.store = svc.build_server(
            "127.0.0.1", 0, mock=True, stage_delay=0.01,
            state_path=cls.state)
        cls.port = cls.server.server_address[1]
        cls.thread = threading.Thread(target=cls.server.serve_forever,
                                      daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.tmp.cleanup()
        os.environ.pop("MAPPER_TOKEN", None)

    def call(self, method, path, body=None, token=None):
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{path}", method=method,
            data=json.dumps(body).encode() if body is not None else None,
            headers={"Content-Type": "application/json",
                     **({"X-Mapper-Token": token} if token else {})})
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                return r.status, json.loads(r.read().decode())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read().decode())

    def screen_and_wait(self, country, limit=4):
        self.screener.last_job_at = 0  # bypass quota cooldown in tests
        code, r = self.call("POST", "/screen",
                            {"country": country, "limit": limit},
                            token="test-mapper-token")
        self.assertEqual(code, 202, r)
        deadline = time.time() + 10
        while time.time() < deadline:
            code, job = self.call("GET", f"/jobs/{r['job_id']}")
            if job["stage"] in ("done", "failed"):
                return job
            time.sleep(0.05)
        self.fail("job did not finish")

    def test_health_reports_mock_and_locks(self):
        code, r = self.call("GET", "/health")
        self.assertEqual(code, 200)
        self.assertEqual(r["mode"], "mock")
        self.assertFalse(r["account_connected"])
        self.assertTrue(r["safety_locks"]["main_account_never_touched"])
        self.assertTrue(r["safety_locks"]["fail_closed_winner"])

    def test_countries(self):
        code, r = self.call("GET", "/countries")
        self.assertEqual(code, 200)
        codes = {c["code"] for c in r["countries"]}
        self.assertTrue({"SG", "JP", "HK", "NO"} <= codes)
        self.assertTrue(r["demo"])

    def test_screen_requires_token_when_set(self):
        code, r = self.call("POST", "/screen", {"country": "SG"})
        self.assertEqual(code, 401)

    def test_screen_unknown_country_rejected(self):
        self.screener.last_job_at = 0
        code, r = self.call("POST", "/screen", {"country": "XX"},
                            token="test-mapper-token")
        self.assertEqual(code, 400)

    def test_full_screen_winner_and_export_masking(self):
        job = self.screen_and_wait("SG", 4)
        self.assertEqual(job["stage"], "done", job.get("error"))
        tiers = [c["tier"] for c in job["candidates"]]
        self.assertIn("residential", tiers)
        self.assertIn("datacenter", tiers)
        self.assertTrue(all(c["demo"] for c in job["candidates"]))
        self.assertTrue(all(c["exit_ip"].startswith("203.0.113.")
                            for c in job["candidates"]))

        code, w = self.call("GET", "/winner?country=SG")
        self.assertEqual(w["tier"], "residential")
        self.assertNotIn("proxy_url", w)
        self.assertIn("••••••", w["proxy_masked"])

        code, ex = self.call("GET", "/export?country=SG")
        self.assertNotIn("proxy_url", ex)
        self.assertIn("••••••", ex["proxy_masked"])

        code, ex2 = self.call("GET", "/export?country=SG",
                              token="test-mapper-token")
        self.assertIn("proxy_url", ex2)
        self.assertTrue(ex2["demo"])

        code, ex3 = self.call("GET", "/export?country=SG", token="wrong")
        self.assertNotIn("proxy_url", ex3)

    def test_results_and_diagnostics(self):
        self.screen_and_wait("JP", 3)
        code, r = self.call("GET", "/results?country=JP")
        self.assertEqual(len(r["candidates"]), 3)
        code, d = self.call("GET", "/diagnostics")
        self.assertEqual(d["mode"], "mock")
        self.assertFalse(d["account_connected"])

    def test_country_shape_matches_live_api(self):
        code, r = self.call("GET", "/countries")
        c = r["countries"][0]
        for k in ("location_id", "country", "country_code",
                  "provider_count", "stable", "strong_privacy"):
            self.assertIn(k, c)

    def test_balance_shape(self):
        code, r = self.call("GET", "/balance")
        self.assertEqual(r["balance_bytes"], 32212254720)
        self.assertFalse(r["guest"])
        self.assertTrue(r["demo"])

    def test_unscreened_country_honest(self):
        code, w = self.call("GET", "/winner?country=KR")
        self.assertIsNone(w["provider"])
        self.assertEqual(w["reason"], "not screened yet")

    def test_state_persisted_mode_600_no_token(self):
        self.screen_and_wait("HK", 2)
        self.assertTrue(os.path.exists(self.state))
        self.assertEqual(oct(os.stat(self.state).st_mode)[-3:], "600")
        with open(self.state) as f:
            raw = f.read()
        self.assertNotIn("test-mapper-token", raw)
        json.loads(raw)  # valid JSON

    def test_cooldown_guard(self):
        self.screener.last_job_at = time.time()
        code, r = self.call("POST", "/screen", {"country": "SG"},
                            token="test-mapper-token")
        self.assertEqual(code, 429)
        self.assertIn("cooldown", r["error"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
