"""Offline parity check against a pinned, local checkout of Freefall. No credentials or input."""
import argparse
import json
import subprocess
import sys
from pathlib import Path

REV = "67d375713405aab12cea4bc5eadab121d822af71"
ROOT = Path(__file__).resolve().parents[1]
GOLDEN = ROOT / "android/app/src/test/resources/freefall-reference.json"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkout", type=Path)
    parser.add_argument("--write", action="store_true", help="replace the test fixture")
    args = parser.parse_args()
    repo = args.checkout.resolve()
    rev = subprocess.check_output(["git", "-C", str(repo), "rev-parse", "HEAD"], text=True).strip()
    if rev != REV:
        raise SystemExit(f"Expected Freefall at {REV}")
    subprocess.run(["git", "-C", str(repo), "diff", "--exit-code", "HEAD", "--", "src/freefall"], check=True)
    sys.path.insert(0, str(repo / "src"))
    sys.dont_write_bytecode = True
    from freefall import commands, instant

    result = {"revision": rev, "fraction": instant.PAGE_FRACTION,
              "repeatMs": int(instant.REPEAT_WINDOW_S * 1000), "motion": [], "elements": []}
    cases = [
        ("page down", 0), ("page up", 0), ("scroll down a full page", 0),
        ("go up half of a screen", 0), ("scroll down half a page", 0),
        ("move up one screen", 0), ("please scroll down a page", 0),
        ("scroll up by 2 notches", 0), ("scroll down 3 lines", 0),
        ("again", 15000), ("again", 15001), ("once more", 700),
        ("keep scrolling", 14000), ("a little more", 3000), ("a bit more", 15001),
        ("scroll down and click", 0), ("scroll down 0 lines", 0),
        ("scroll up 999 notches", 0), ("scroll down\nclick", 0),
    ]
    for text, age in cases:
        intent = instant.match(text, last_scroll=(0, 0, -850), now=age / 1000)
        line = instant.plan(intent, 660, 1000)[0] if intent else None
        result["motion"].append({"text": text, "age": age, "dy": int(line.split()[-1]) if line else None})

    for text in ["point #1", 'point #1 "Hint"', "press #1", "click #1", "click #2", "click #4",
                 "point #7", 'press #1 "twice"', "click #0", "press #1 and click #2"]:
        parsed = commands.parse_line(text, elements={1: {"enabled": True}, 2: {"enabled": False}})
        result["elements"].append({"text": text, "action": getattr(parsed, "verb", None)})

    encoded = json.dumps(result, ensure_ascii=False, indent=2) + "\n"
    if args.write:
        GOLDEN.parent.mkdir(parents=True, exist_ok=True)
        GOLDEN.write_text(encoded, encoding="utf-8", newline="\n")
    if GOLDEN.read_text(encoding="utf-8") != encoded:
        raise SystemExit("The pinned reference cases changed. Inspect before regenerating.")
    print(f"Freefall {rev[:8]}: {len(cases)} motion and {len(result['elements'])} element cases match.")


if __name__ == "__main__":
    main()
