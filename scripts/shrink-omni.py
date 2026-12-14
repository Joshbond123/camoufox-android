#!/usr/bin/env python3
"""Rewrite an omni.ja archive, dropping components Camoufox never ships.

Stripped (Gecko degrades gracefully for all of these):
  moz-src/                                      debug source-map sources
  chrome/devtools/                              remote devtools (never opened)
  chrome/toolkit/content/global/ml/              on-device translate/summarize models
  chrome/toolkit/content/global/third_party/d3/  devtools charting lib
  modules/translations/                         translate-page feature
  localization/ except en*                      l10n strings (fallback: en)
  hyphenation/ except hyph_en*                  hyphenation dictionaries (en only)

Kept on purpose: chrome/pdfjs (in-browser PDF), chrome/toolkit certviewer
(certificate UI), defaults/ (security state), actors/, everything Gecko
needs to boot.

Usage: shrink-omni.py <in.ja> <out.ja>
"""

import io
import sys
import zipfile

DROP_PREFIXES = (
    "moz-src/",
    "chrome/devtools/",
    "chrome/toolkit/content/global/ml/",
    "chrome/toolkit/content/global/third_party/d3/",
    "modules/translations/",
)
# Prefixes that survive the locale/dictionary filters (en, en-CA, en-GB, ...).
KEEP_LOCALIZATION_PREFIX = "localization/en"
KEEP_HYPHENATION_PREFIX = "hyphenation/hyph_en"


def drop(name: str) -> bool:
    if any(name.startswith(p) for p in DROP_PREFIXES):
        return True
    if name.startswith("localization/") and not name.startswith(KEEP_LOCALIZATION_PREFIX):
        return True
    if name.startswith("hyphenation/") and not name.startswith(KEEP_HYPHENATION_PREFIX):
        return True
    return False


def main(argv):
    if len(argv) != 3:
        raise SystemExit(__doc__)
    src_path, out_path = argv[1], argv[2]
    buf = io.BytesIO()
    with zipfile.ZipFile(src_path) as src, zipfile.ZipFile(buf, "w") as out:
        kept = dropped = 0
        for info in src.infolist():
            if drop(info.filename):
                dropped += 1
                continue
            out.writestr(info, src.read(info.filename))
            kept += 1
    payload = buf.getvalue()
    with open(out_path, "wb") as fh:
        fh.write(payload)
    print(f"omni.ja: kept {kept} entries, dropped {dropped} -> {out_path}")


if __name__ == "__main__":
    main(sys.argv)
