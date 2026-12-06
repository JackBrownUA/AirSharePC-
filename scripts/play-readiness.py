#!/usr/bin/env python3
"""AirShare PC - Google Play readiness gate."""
import json, os, re, struct, subprocess, sys, glob

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
APP = os.path.join(ROOT, "app")
MAIN = os.path.join(APP, "src", "main")
args = set(sys.argv[1:])
results = []

def add(level, cid, msg):
    results.append((level, cid, msg))

def read(path):
    try:
        with open(path, encoding="utf-8") as f:
            return f.read()
    except OSError:
        return None

def png_size(path):
    try:
        with open(path, "rb") as f:
            h = f.read(24)
        if h[:8] != b"\x89PNG\r\n\x1a\n":
            return None
        return struct.unpack(">II", h[16:24])
    except OSError:
        return None

gradle = read(os.path.join(APP, "build.gradle.kts")) or ""
def gnum(key):
    m = re.search(r"\b" + key + r"\s*=\s*(\d+)", gradle)
    return int(m.group(1)) if m else None
target, compile_, minsdk = gnum("targetSdk"), gnum("compileSdk"), gnum("minSdk")
if target is None or target < 36:
    add("BLOCKER", "target-api", f"targetSdk={target}; Google Play requires API 36")
else:
    add("INFO", "target-api", f"targetSdk={target}, compileSdk={compile_}, minSdk={minsdk}")
if compile_ is not None and target is not None and compile_ < target:
    add("BLOCKER", "compile-sdk", "compileSdk is lower than targetSdk")
if not re.search(r'applicationId\s*=\s*"[a-z][\w.]+"', gradle):
    add("BLOCKER", "app-id", "applicationId not found")
if "isMinifyEnabled = true" not in gradle:
    add("WARN", "minify", "release build is not minified")

mf = read(os.path.join(MAIN, "AndroidManifest.xml")) or ""
perms = set(re.findall(r'uses-permission[^>]*android:name="android\.permission\.([A-Z_]+)"', mf))
for tag in re.finditer(r"<(activity|service|receiver|provider)\b([^>]*)>", mf):
    if "android:exported" not in tag.group(2):
        add("BLOCKER", "exported", f"<{tag.group(1)}> without android:exported")
for p in ("MANAGE_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "FOREGROUND_SERVICE_DATA_SYNC"):
    if p in perms:
        add("WARN", "declaration:" + p, f"Requires Play Console declaration ({p})")
if "FOREGROUND_SERVICE_DATA_SYNC" in perms and 'foregroundServiceType="dataSync"' not in mf:
    add("BLOCKER", "fgs-type", "dataSync permission without foregroundServiceType")

ci = read(os.path.join(ROOT, ".github", "workflows", "build-apk.yml")) or ""
if "bundleRelease" not in ci:
    add("BLOCKER", "aab", "CI does not build AAB (bundleRelease)")
if "KEYSTORE_BASE64" not in ci:
    add("BLOCKER", "signing", "no release signing step in CI")

play = os.path.join(ROOT, "play")
def need(rel, check=None, level="BLOCKER", hint=""):
    p = os.path.join(play, rel)
    if not os.path.exists(p):
        add(level, "play:" + rel, "missing " + hint)
        return None
    txt = read(p)
    if check and txt is not None:
        err = check(txt.strip())
        if err:
            add(level, "play:" + rel, err)
    return txt

need("privacy-policy-url.txt", lambda t: None if re.match(r"^https://\S+$", t) else "must contain public https URL", hint="(privacy policy URL)")
for loc in ("en-US",):
    need(f"listing/{loc}/title.txt", lambda t: None if 0 < len(t) <= 30 else f"title 1-30 chars (now {len(t)})")
    need(f"listing/{loc}/short-description.txt", lambda t: None if 0 < len(t) <= 80 else f"short desc 1-80 chars (now {len(t)})")
    need(f"listing/{loc}/full-description.txt", lambda t: None if 80 <= len(t) <= 4000 else f"full desc 80-4000 chars (now {len(t)})")
    need(f"listing/{loc}/release-notes.txt", lambda t: None if 0 < len(t) <= 500 else f"release notes 1-500 chars (now {len(t)})")

sz = png_size(os.path.join(play, "assets", "icon-512.png"))
if sz != (512, 512):
    add("BLOCKER", "play:icon-512", f"play/assets/icon-512.png must be 512x512 PNG (found {sz})")
sz = png_size(os.path.join(play, "assets", "feature-graphic.png"))
if sz != (1024, 500):
    add("BLOCKER", "play:feature-graphic", f"play/assets/feature-graphic.png must be 1024x500 PNG (found {sz})")
shots = glob.glob(os.path.join(play, "assets", "screenshots", "phone", "*.png")) + glob.glob(os.path.join(play, "assets", "screenshots", "phone", "*.jpg"))
if len(shots) < 2:
    add("BLOCKER", "play:screenshots", f"need at least 2 phone screenshots (found {len(shots)})")
for rel in ("data-safety.md", "content-rating.md", "app-access.md", "declarations/all-files-access.md", "declarations/foreground-service.md", "declarations/photo-video-permissions.md"):
    t = need(rel, hint="(Play Console answers)")
    if t and "TODO" in t:
        add("BLOCKER", "play:" + rel, "contains TODO")
need("declarations/demo-video-url.txt", lambda t: None if re.match(r"^https://\S+$", t) else "must contain https URL of demo video", hint="(demo video link)")

pending, done = [], 0
chk = read(os.path.join(play, "manual-checklist.md")) or ""
for line in chk.splitlines():
    m = re.match(r"\s*-\s*\[( |x|X)\]\s*(.+)", line)
    if m:
        if m.group(1) == " ":
            pending.append(m.group(2))
        else:
            done += 1
if not chk:
    add("BLOCKER", "manual-checklist", "play/manual-checklist.md missing")

order = {"BLOCKER": 0, "WARN": 1, "INFO": 2}
results.sort(key=lambda r: order[r[0]])
blockers = [r for r in results if r[0] == "BLOCKER"]
warns = [r for r in results if r[0] == "WARN"]
for lvl, cid, msg in results:
    print(f"[{lvl:7}] {cid}: {msg}")
print(f"\nmanual checklist: {done} done, {len(pending)} pending")
ready = not blockers and not pending
print(f"BLOCKERS: {len(blockers)}   WARNINGS: {len(warns)}   MANUAL PENDING: {len(pending)}")
print("VERDICT: " + ("READY FOR PLAY" if ready else "NOT READY"))
sys.exit(0 if ready else 1)
