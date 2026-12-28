"""Check the character counts in store/listing.md against the Play limits."""
import re, sys, pathlib
text = pathlib.Path(__file__).with_name("listing.md").read_text(encoding="utf-8")
limits = {"App name": 30, "Short description": 80, "Full description": 4000}
bad = 0
for m in re.finditer(r"### (.+?) \((\d+) / (\d+) characters\)\n\n```text\n(.*?)\n```", text, re.S):
    title, claimed, limit, body = m.group(1), int(m.group(2)), int(m.group(3)), m.group(4)
    n = len(body)
    flag = "OK" if n == claimed and n <= limits[title] else "FAIL"
    bad += flag == "FAIL"
    print(f"{flag} {title}: {n} (claimed {claimed}, limit {limits[title]})")
sys.exit(1 if bad else 0)
