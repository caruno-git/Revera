"""Build the offline ten-band catalog from a local checkout of jaakkopasanen/AutoEq."""
import argparse
import re
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("checkout", type=Path)
args = parser.parse_args()
results = args.checkout / "results"
out = Path(__file__).resolve().parents[1] / "base/app/src/main/assets/autoeq"
frequencies = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]
rows = []
for file in results.glob("*/*/*/* FixedBandEQ.txt"):
    source, rig, model, _ = file.relative_to(results).parts
    preamp, *filters = file.read_text(encoding="utf-8-sig").strip().splitlines()
    match = re.fullmatch(r"Preamp: ([-.\d]+) dB", preamp)
    if not match or len(filters) != len(frequencies):
        raise ValueError(file)
    values = [match[1]]
    for i, (hz, line) in enumerate(zip(frequencies, filters), 1):
        band = re.fullmatch(rf"Filter {i}: ON PK Fc {hz} Hz Gain ([-.\d]+) dB Q 1\.41", line)
        if not band or not -12 <= float(band[1]) <= 12:
            raise ValueError((file, line))
        values.append(band[1])
    rows.append((model, source + " · " + rig, " ".join(values)))
if not rows:
    raise ValueError("No fixed-band profiles found")
out.mkdir(parents=True, exist_ok=True)
(out / "profiles.tsv").write_text("".join("\t".join(row) + "\n" for row in sorted(rows, key=lambda r: (r[0].casefold(), r[1]))), encoding="utf-8")
(out / "LICENSE.txt").write_bytes((args.checkout / "LICENSE").read_bytes())
print(f"{len(rows)} profiles")
