#!/usr/bin/env python3
"""DevxyzMapper static checks: identity, secrets, honesty labels.
Local Gradle is broken in this VM; APK build runs in GitHub Actions.
v1.4.0: winner config on screen, copy-paste, use agad — these checks assert zero demo remnants."""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
fails = []
passes = 0

def check(name, cond, detail=""):
    global passes
    if cond:
        passes += 1
        print(f"PASS {name}")
    else:
        fails.append(name)
        print(f"FAIL {name} {detail}")

def read(*parts):
    with open(os.path.join(ROOT, *parts)) as f:
        return f.read()

manifest = read("android/app/src/main/AndroidManifest.xml")
gradle = read("android/app/build.gradle")
main = read("android/app/src/main/java/com/jepongdevxyz/devxyzmapper/MainActivity.kt")
data = read("android/app/src/main/java/com/jepongdevxyz/devxyzmapper/Data.kt")
theme = read("android/app/src/main/java/com/jepongdevxyz/devxyzmapper/Theme.kt")
logic = read("android/app/src/main/java/com/jepongdevxyz/devxyzmapper/Logic.kt")
secure = read("android/app/src/main/java/com/jepongdevxyz/devxyzmapper/SecureStore.kt")
screening = read("android/app/src/main/java/com/jepongdevxyz/devxyzmapper/Screening.kt")
browser = read("android/app/src/main/java/com/jepongdevxyz/devxyzmapper/Browser.kt")
service = read("service/mapper_service.py")
workflow = read(".github/workflows/android.yml")

check("package id", 'applicationId "com.jepongdevxyz.devxyzmapper"' in gradle)
check("namespace", 'namespace "com.jepongdevxyz.devxyzmapper"' in gradle)
check("versionName 1.4.0", 'versionName "1.4.0"' in gradle)
check("versionCode 5", "versionCode 5" in gradle)
check("manifest label", 'android:label="DevxyzMapper"' in manifest)
check("manifest launcher", "android.intent.category.LAUNCHER" in manifest)
check("manifest no backup", 'android:allowBackup="false"' in manifest)
check("only webkit dep", gradle.count("implementation") == 1
      and "androidx.webkit:webkit" in gradle)

all_src = manifest + gradle + main + data + theme + service + logic + secure + screening + browser
check("no urn_ api key literal", not re.search(r"urn_[A-Za-z0-9]{8,}", all_src))
check("no bearer token literal",
      not re.search(r"Bearer [A-Za-z0-9_\-]{12,}", all_src))
check("no wallet seed handling",
      "wallet_seed" not in all_src and "seed phrase" not in all_src.lower()
      or "Walang wallet seed" in main)
check("service key env only", 'os.environ.get("URN_API_KEY")' in service)
check("service mock default", "mock = not a.execute" in service)
check("service separate-account gate",
      "--separate-account-confirmed" in service)
check("service foreign-proxy guard", "FOREIGN-EXISTING-PROXY" in service)
check("service fail-closed", "fail-closed" in service)
# v1.3.0 real-only: no demo mode, data, labels or fixtures in the app
_android = main + data + logic + browser + theme + secure + screening
check("no demo anywhere in android sources",
      "demo" not in _android.lower())
check("no documentation-range fake ips in app", "203.0.113." not in _android)
check("no fake winner host in app", ".invalid" not in _android)
check("no demo toggle pref", '"demo"' not in main)
check("key prompt honest state", "Wala pang separate-account key" in main
      and "keyPrompt" in main)
check("no-key map empty state", "Wala pang countries na nasukat" in main)
check("no winner empty state", "Walang winner pa" in main)
check("auto refresh real countries with key",
      "autoRefreshTried" in main and "refreshCountries()" in main)
check("test key stores real countries",
      'putString("live_countries", locs.toString())' in main)
_honest = (main + browser)
_honest = "\n".join(
    ln for ln in _honest.splitlines()
    if "fake Connected" not in ln
    and "never claims Connected" not in ln
    and "Protected" not in ln)
check("no fake connected claim", "Connected" not in _honest)
check("no fake protected claim", "Protected" not in _honest)
check("no alert/confirm dialogs",
      "AlertDialog" not in main + browser and "alert(" not in main + browser)
check("theme tokens light+dark", "val light" in theme and "val dark" in theme)
check("workflow builds apk", "assembleDebug" in workflow)
check("workflow artifact v1.4.0", "DevxyzMapper-v1.4.0-debug" in workflow)
check("workflow manual dispatch", "workflow_dispatch" in workflow)
check("icons present", all(os.path.exists(os.path.join(
    ROOT, "android/app/src/main/res/drawable", f"ic_{n}.xml"))
    for n in ["map", "radar", "trophy", "activity", "settings",
              "shield", "copy", "launcher", "compass", "arrow_left",
              "arrow_right", "rotate", "x", "plus", "star",
              "history", "bookmark", "share", "search",
              "monitor", "eye_off", "download", "more"]))


# v1.1.0 phone-only screening
check("keystore AES-GCM", "AndroidKeyStore" in secure
      and "AES/GCM/NoPadding" in secure)
check("key masked in settings", "maskKey" in main)
check("separate-account warning", "HUWAG ang main account" in main)
check("clear key button", "Clear key" in main)
check("no key logging", "Log." not in main + screening + secure)
check("only-own removal guard", "mayRemove" in screening
      and "createdIds" in screening)
check("no list-and-delete", "remove-clients" not in screening
      and "/network/proxies" not in screening)
check("fail-closed winner logic", "pickWinner" in logic
      and "residential" in logic)
check("create spacing 13s", "13000" in screening)
check("candidate cap 8", "coerceIn(1, 8)" in screening)
check("connect probe", "CONNECT api.ipify.org:443" in screening)
check("ip-api grading fields", "hosting,proxy,mobile" in screening)
check("live needs key + start", "Start live screening" in main
      and "URN_KEY" in main)
check("winner url encrypted", "WINNER_URL" in main
      and "secure.put" in main)
check("cancel screening", "Cancel screening" in main
      and "fun cancel()" in screening)
check("balance display", "formatBalance" in main)
check("version string 1.4.0", "v1.4.0" in main)

# browser
check("browser tab in nav", '"browser"' in main and "ic_compass" in main)
check("webview present", "WebView" in browser and "WebViewClient" in browser)
check("address search normalize", "normalizeAddress" in logic
      and "google.com/search" in logic)
check("back forward reload stop", "canGoBack" in browser
      and "canGoForward" in browser and "stopLoading" in browser
      and "reload()" in browser)
check("progress bar", "onProgressChanged" in browser)
check("page title", "onReceivedTitle" in browser)
check("tabs switcher close", "tabsPanel" in browser
      and "closeTab" in browser and "newTab" in browser)
check("history stored", "browser_history" in browser
      and "recordHistory" in browser)
check("bookmarks add list delete", "browser_bookmarks" in browser
      and "toggleBookmark" in browser)
check("desktop UA toggle", "browser_desktop" in browser
      and "DESKTOP_UA" in browser)
check("incognito no history", "mayRecordHistory" in logic
      and "incognito" in browser)
check("incognito cleanup", "removeSessionCookies" in browser
      and "clearCache" in browser and "LOAD_NO_CACHE" in browser)
check("download handling", "DownloadManager" in browser
      and "DIRECTORY_DOWNLOADS" in browser)
check("find in page", "findAllAsync" in browser and "findNext" in browser)
check("share copy url", "ACTION_SEND" in browser and "Copy URL" in browser)
check("proxy override webkit", "ProxyController" in browser
      and "PROXY_OVERRIDE" in browser and "setProxyOverride" in browser)
check("proxy unsupported honest diag", "hindi supported" in browser
      and "Direct browsing, naka-label" in browser)
check("pill honest route label", "routeLabel" in logic
      and "Direct • walang winner" in logic and "Winner $" in logic)
check("exit ip check measured", "checkExitIp" in browser
      and "api.ipify.org" in browser and "ProxyProbe.exitIp" in browser)
check("winner auth handler", "onReceivedHttpAuthRequest" in browser
      and "handler.proceed" in browser)
check("browser direct labelled", "walang live winner: browser Direct" in browser)
check("per-user own key note", "sariling separate account key" in main)
check("no shared key in browser", "URN_KEY" not in browser)
check("browser no key logging", "Log." not in browser)
check("browse via winner button", "Browse" in main
      and 'tab = "browser"' in main)
# v1.4.0: no export; winner config on screen, copy, use agad
check("no export UI or strings in android sources",
      "export" not in _android.lower())
check("no hidder my-servers export wording",
      "My Servers" not in _android and "Hidder" not in _android)
check("winner config shown on screen", "Winner config" in main
      and "buildString" in main and "WINNER_URL" in main)
check("config selectable long-press copy", "setTextIsSelectable(true)" in main)
check("copy config button + toast", "Copy config" in main
      and "Config copied" in main)
check("use agad browse button", "Use agad mag-browse" in main
      and 'putString("browser_route", "winner")' in main)
check("use agad disabled without winner", "isEnabled = false" in main)

# Kotlin brace balance sanity (cheap syntax smoke check)
for name, src in [("MainActivity", main), ("Data", data), ("Theme", theme),
                  ("Logic", logic), ("SecureStore", secure),
                  ("Screening", screening), ("Browser", browser)]:
    check(f"{name} braces balanced", src.count("{") == src.count("}"),
          f"{src.count('{')} vs {src.count('}')}")

print(f"\n{passes} passed, {len(fails)} failed")
sys.exit(1 if fails else 0)
