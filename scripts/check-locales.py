#!/usr/bin/env python3
"""Check locales: identical keys, identical {placeholders}, and unused key count."""
import glob, json, os, re, sys

BASE = "app/src/main/assets/web/locales/"
DYNAMIC_PREFIXES = ()
data = {os.path.basename(f)[:-5]: json.load(open(f, encoding="utf-8")) for f in sorted(glob.glob(BASE + "*.json"))}
en = data["en"]
errors = []

for code, d in data.items():
    for k in sorted(set(en) - set(d)):
        errors.append(f"{code}: missing key {k}")
    for k in sorted(set(d) - set(en)):
        errors.append(f"{code}: extra key {k}")

ph = lambda s: sorted(re.findall(r"\{(\w+)\}", s))
for k in en:
    for code, d in data.items():
        if k in d and ph(d[k]) != ph(en[k]):
            errors.append(f"{code}:{k}: placeholders {ph(d[k])} != {ph(en[k])}")

files = (
    glob.glob("app/src/main/java/**/*.kt", recursive=True)
    + glob.glob("app/src/main/assets/web/*.js")
    + glob.glob("app/src/main/assets/web/*.html")
)
code_all = "\n".join(open(f, encoding="utf-8").read() for f in files)
unused = [k for k in en if k not in code_all and not k.startswith(DYNAMIC_PREFIXES)]
print(f"keys: {len(en)}; unused: {len(unused)}")
if "--list-unused" in sys.argv:
    print("\n".join(unused))
if errors:
    print("\n".join(errors))
    sys.exit(1)
if "--strict-unused" in sys.argv and unused:
    sys.exit(1)
print("OK")
