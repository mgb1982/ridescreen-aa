# Checks the length limits of the Google Play listings: py docs/store/check.py
import glob, os, re, sys
LIMITS = [30, 80, 4000, 500]
bad = 0
for f in sorted(glob.glob(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'PLAY-STORE-*.md'))):
    parts = [p.strip() for p in re.split(r'^## .*$', open(f, encoding='utf-8').read(), flags=re.M)[1:]]
    ok = len(parts) == 4 and all(0 < len(p) <= m for p, m in zip(parts, LIMITS))
    bad += not ok
    print('ok ' if ok else 'BAD', os.path.basename(f), [len(p) for p in parts])
sys.exit(1 if bad else 0)
