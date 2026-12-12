#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
MathHandwrite — APK size optimization / Worker 1 (font-subsetting).

Subsets the three Chinese pen-handwriting TTFs down to the character set that a
handwriting-notes app actually needs, keeping 100% of everyday Simplified
Chinese (all of GB2312: 6763 hanzi + CJK punctuation + Greek + Cyrillic +
circled numbers + Roman numerals), English, digits, punctuation, Greek letters
and math symbols.

Pipeline per font:  subset -> write temp file -> validate -> atomic replace.
Originals are never modified in place before validation.

Usage:
    python scripts/subset_fonts.py                # subset the 3 fonts in place
    python scripts/subset_fonts.py --dry-run      # report charset only, write nothing
    python scripts/subset_fonts.py --verify-only  # validate existing fonts
    python scripts/subset_fonts.py --keep-backup  # also keep *.orig.ttf copies

Exit code 0 = every font valid, smaller, and 100% math-sample coverage.
"""

from __future__ import annotations

import argparse
import os
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
PROJECT_ROOT = os.path.dirname(HERE)

DEFAULT_FONTS_DIR = os.path.join(
    PROJECT_ROOT, "app", "src", "main", "assets", "fonts"
)

# The three heavy Chinese handwriting faces. Caveat-Regular.ttf is already
# ~403 KB and is deliberately left alone.
#
# Step 1 (font refresh): the cartoon/rounded XiaolaiSC and the Yozai default were
# dropped in favour of two genuinely hand-written student faces —
#   StudentHand-Regular.ttf  == SSYingFengShouXieTi (063-SSYingFengShouXieTi),
#                               real gel-pen homework writing, 6763/6763 GB2312
#   LongCang-Regular.ttf     == Google Fonts "Long Cang", thin flowing brush pen
#                               script, 6763/6763 GB2312
TARGET_FONTS = [
    "StudentHand-Regular.ttf",
    "LongCang-Regular.ttf",
    "JasonHandwriting-Regular.ttf",
]

# 136-char Chinese math sample (quadratic functions / definite integrals notes).
# Must be covered 100% — zero missing codepoints — after subsetting.
MATH_SAMPLE = (
    "高中数学二次函数与定积分手写笔记已知满足且图象顶点横坐标为求的解析式"
    "与最小值解题步骤由得代入两点条件列方程组两式相减所以配方求最值因此当"
    "取得判别式求根公式两根完全吻合拓展复核由于说明大部分位于轴下方结论"
    "一致均值不等式对照零点0123456789abcdefxyz+-=()"
)

# Continuously covered Unicode ranges kept on top of GB2312.
EXTRA_RANGES = [
    (0x0020, 0x007E),  # Basic Latin (space .. ~)
    (0x00A0, 0x00FF),  # Latin-1 Supplement
    (0x0370, 0x03FF),  # Greek and Coptic
    (0x2000, 0x206F),  # General Punctuation
    (0x2070, 0x209F),  # Superscripts and Subscripts
    (0x20A0, 0x20CF),  # Currency Symbols
    (0x2100, 0x214F),  # Letterlike Symbols (№, ℉, ℃, ...)
    (0x2150, 0x218F),  # Number Forms
    (0x2190, 0x21FF),  # Arrows
    (0x2200, 0x22FF),  # Mathematical Operators
    (0x2300, 0x23FF),  # Miscellaneous Technical
    (0x2460, 0x24FF),  # Enclosed Alphanumerics
    (0x2500, 0x257F),  # Box Drawing
    (0x25A0, 0x25FF),  # Geometric Shapes
    (0x2600, 0x26FF),  # Miscellaneous Symbols
    (0x3000, 0x303F),  # CJK Symbols and Punctuation
    (0xFF00, 0xFFEF),  # Halfwidth and Fullwidth Forms
]

# Extra glyphs outside GB2312 that show up in exam / math / note content.
EXTRA_CHARS = "〇丨丿丶℃℉№·—…“”‘’《》【】（）、￥"

# Required sfnt tables for a usable Android TrueType font.
REQUIRED_TABLES = [
    "cmap", "glyf", "head", "hhea", "hmtx", "loca", "maxp", "name", "post", "OS/2",
]

TRUETYPE_MAGIC = (b"\x00\x01\x00\x00", b"true", b"OTTO")


# --------------------------------------------------------------------------- #
# Character set construction
# --------------------------------------------------------------------------- #
def build_gb2312_charset() -> set:
    """All codepoints reachable through GB2312 lead 0xA1..0xF7 / trail 0xA1..0xFE.

    Iterating the two-byte code space and decoding with 'gb2312' yields the full
    Level-1 + Level-2 hanzi set (6763 chars) plus CJK punctuation, Greek,
    Cyrillic, circled digits and Roman numerals, all in one pass.
    """
    chars = set()
    for lead in range(0xA1, 0xF8):
        for trail in range(0xA1, 0xFF):
            try:
                decoded = bytes([lead, trail]).decode("gb2312")
            except UnicodeDecodeError:
                continue
            if len(decoded) == 1:
                chars.add(ord(decoded))
    return chars


def build_charset():
    """Return (codepoint set, stats dict)."""
    gb = build_gb2312_charset()

    ranged = set()
    for lo, hi in EXTRA_RANGES:
        ranged.update(range(lo, hi + 1))

    extras = set(ord(c) for c in EXTRA_CHARS)

    chars = gb | ranged | extras
    # Drop control characters and surrogates that no font maps anyway.
    chars = set(cp for cp in chars if cp >= 0x20 and not (0xD800 <= cp <= 0xDFFF))

    stats = {
        "gb2312": len(gb),
        "ranges": len(ranged),
        "extras": len(extras),
        "total": len(chars),
    }
    return chars, stats


# --------------------------------------------------------------------------- #
# Subsetting
# --------------------------------------------------------------------------- #
def subset_font(src, dst, unicodes):
    """Subset src -> dst keeping all layout features, dropping hinting."""
    from fontTools import subset as ft_subset
    from fontTools.ttLib import TTFont

    font = TTFont(src, recalcTimestamp=False)

    # Build the plan through the public Options class so behaviour matches
    # pyftsubset, but in-process (no PATH / subprocess dependency).
    plan = ft_subset.Options()
    plan.layout_features = ["*"]        # keep GSUB/GPOS lookups
    plan.layout_scripts = ["*"]         # keep CJK script coverage
    plan.name_IDs = ["*"]               # preserve family / style naming
    plan.name_legacy = False            # drop old Mac name records
    plan.name_languages = ["*"]
    plan.notdef_outline = True
    plan.recommended_glyphs = True      # .notdef, space, etc.
    plan.glyph_names = False            # drop post table glyph names
    plan.symbol_cmap = False
    plan.legacy_cmap = True             # keep cmap format 4 for older Android
    plan.passthrough_tables = False
    plan.prune_unicode_ranges = True
    plan.recalc_bounds = True
    plan.recalc_timestamp = False
    plan.canonical_order = True
    plan.hinting = False                # drop fpgm/prep/cvt/gasp — Skia ignores them
    plan.desubroutinize = False
    plan.drop_tables = list(ft_subset.Options().drop_tables)
    for extra in ("DSIG", "FFTM", "PfEd", "TeX"):
        if extra not in plan.drop_tables:
            plan.drop_tables.append(extra)

    subsetter = ft_subset.Subsetter(options=plan)
    subsetter.populate(unicodes=unicodes)
    subsetter.subset(font)

    font.save(dst)
    font.close()


# --------------------------------------------------------------------------- #
# Verification
# --------------------------------------------------------------------------- #
def read_sfnt_version(path):
    with open(path, "rb") as fh:
        return fh.read(4)


def iter_cmap(font):
    cps = set()
    for table in font["cmap"].tables:
        cps.update(table.cmap.keys())
    return cps


def verify_font(path, min_glyphs=1):
    """Validate a TTF; raise AssertionError on hard failure. Returns metrics."""
    from fontTools.ttLib import TTFont

    if not os.path.isfile(path):
        raise AssertionError("%s: missing" % path)

    size = os.path.getsize(path)
    magic = read_sfnt_version(path)
    if magic not in TRUETYPE_MAGIC:
        raise AssertionError(
            "%s: bad sfnt header %r (not a TrueType/OpenType font)" % (path, magic)
        )

    font = TTFont(path, lazy=False)
    tables = set(font.keys())
    missing = [t for t in REQUIRED_TABLES if t not in tables]
    if missing:
        raise AssertionError("%s: missing required tables %s" % (path, missing))

    num_glyphs = font["maxp"].numGlyphs
    cmap_cps = iter_cmap(font)
    font.close()

    if num_glyphs < min_glyphs:
        raise AssertionError(
            "%s: numGlyphs %d < expected minimum %d" % (path, num_glyphs, min_glyphs)
        )
    if not cmap_cps:
        raise AssertionError("%s: empty cmap" % path)

    return {
        "size": size,
        "magic": magic,
        "num_glyphs": num_glyphs,
        "cmap_count": len(cmap_cps),
        "cmap": cmap_cps,
        "tables": len(tables),
    }


def sample_report(cmap_cps, sample):
    """Return (missing_count, missing_chars) for the sample string."""
    missing = [c for c in dict.fromkeys(sample) if ord(c) not in cmap_cps]
    return len(missing), missing


def gb2312_hanzi_coverage(cmap_cps):
    """(covered, total) GB2312 hanzi coverage for one font's cmap."""
    hanzi = set(cp for cp in build_gb2312_charset() if 0x4E00 <= cp <= 0x9FA5)
    return len(hanzi & cmap_cps), len(hanzi)


# --------------------------------------------------------------------------- #
# Main
# --------------------------------------------------------------------------- #
def main(argv=None):
    ap = argparse.ArgumentParser(description="Subset MathHandwrite handwriting fonts")
    ap.add_argument("--fonts-dir", default=DEFAULT_FONTS_DIR)
    ap.add_argument("--dry-run", action="store_true", help="report only")
    ap.add_argument("--verify-only", action="store_true", help="verify without writing")
    ap.add_argument("--keep-backup", action="store_true", help="keep *.orig.ttf copies")
    args = ap.parse_args(argv)

    fonts_dir = os.path.abspath(args.fonts_dir)
    if not os.path.isdir(fonts_dir):
        print("ERROR: fonts dir not found: %s" % fonts_dir, file=sys.stderr)
        return 2

    unicodes, stats = build_charset()

    print("=" * 78)
    print("MathHandwrite font subsetting")
    print("=" * 78)
    print("fonts dir            : %s" % fonts_dir)
    print(
        "charset              : %d codepoints "
        "(GB2312=%d, ranges=%d, extras=%d)"
        % (stats["total"], stats["gb2312"], stats["ranges"], stats["extras"])
    )
    print(
        "math sample          : %d chars, %d unique"
        % (len(MATH_SAMPLE), len(set(MATH_SAMPLE)))
    )
    print("-" * 78)

    failures = []
    rows = []

    for name in TARGET_FONTS:
        path = os.path.join(fonts_dir, name)
        if not os.path.isfile(path):
            failures.append("%s: MISSING" % name)
            print("[SKIP] %s: not found" % name)
            continue

        before = os.path.getsize(path)
        print("\n[%s] before = %s bytes (%.2f MiB)" % (name, format(before, ","), before / 1048576.0))

        if args.verify_only:
            try:
                info = verify_font(path)
            except AssertionError as exc:
                failures.append("%s: %s" % (name, exc))
                print("  FAIL   : %s" % exc)
                continue
            miss_n, miss_c = sample_report(info["cmap"], MATH_SAMPLE)
            rows.append({
                "name": name, "before": before, "after": before,
                "glyphs": info["num_glyphs"], "cmap": info["cmap_count"],
                "missing": miss_n,
                "hanzi": gb2312_hanzi_coverage(info["cmap"]),
            })
            if miss_n:
                failures.append(
                    "%s: sample missing %d -> %s" % (name, miss_n, "".join(miss_c))
                )
            print(
                "  verify : glyphs=%d cmap=%d sample_missing=%d hanzi=%d/%d"
                % (info["num_glyphs"], info["cmap_count"], miss_n,
                   *gb2312_hanzi_coverage(info["cmap"]))
            )
            continue

        if args.dry_run:
            print("  (dry-run: no file written)")
            continue

        fd, tmp = tempfile.mkstemp(
            prefix=name + ".", suffix=".subset.tmp", dir=fonts_dir
        )
        os.close(fd)
        try:
            subset_font(path, tmp, unicodes)
            after = os.path.getsize(tmp)

            if after >= before:
                raise AssertionError(
                    "subset not smaller: %s >= %s"
                    % (format(after, ","), format(before, ","))
                )

            info = verify_font(tmp, min_glyphs=1000)
            miss_n, miss_c = sample_report(info["cmap"], MATH_SAMPLE)
            if miss_n:
                raise AssertionError(
                    "sample coverage incomplete: %d missing -> %s"
                    % (miss_n, "".join(miss_c))
                )

            uncovered = len(unicodes - info["cmap"])

            if args.keep_backup:
                backup = path + ".orig.ttf"
                if not os.path.exists(backup):
                    os.replace(path, backup)

            os.replace(tmp, path)  # atomic swap on the same volume

            pct = (1 - after / float(before)) * 100
            print(
                "  after  = %s bytes (%.2f MiB)  -%.2f%%"
                % (format(after, ","), after / 1048576.0, pct)
            )
            print(
                "  glyphs = %d, cmap = %d entries, tables = %d"
                % (info["num_glyphs"], info["cmap_count"], info["tables"])
            )
            if uncovered:
                print(
                    "  note   : %d requested codepoints absent from this face "
                    "(not in its original cmap)" % uncovered
                )

            rows.append({
                "name": name, "before": before, "after": after,
                "glyphs": info["num_glyphs"], "cmap": info["cmap_count"],
                "missing": miss_n,
                "hanzi": gb2312_hanzi_coverage(info["cmap"]),
            })

            hc, ht = gb2312_hanzi_coverage(info["cmap"])
            if hc < ht:
                print(
                    "  warn   : GB2312 hanzi %d/%d (%.2f%%) — shortfall comes from "
                    "the source face, subsetting cannot add glyphs"
                    % (hc, ht, hc * 100.0 / ht)
                )
        except AssertionError as exc:
            failures.append("%s: %s" % (name, exc))
            print("  FAIL   : %s" % exc)
        except Exception as exc:  # noqa: BLE001 - report, never leave a temp file
            failures.append("%s: %s: %s" % (name, type(exc).__name__, exc))
            print("  ERROR  : %s: %s" % (type(exc).__name__, exc))
        finally:
            if os.path.exists(tmp):
                try:
                    os.remove(tmp)
                except OSError:
                    pass

    # ---- summary ---------------------------------------------------------- #
    print("\n" + "=" * 78)
    print("SUMMARY")
    print("=" * 78)
    print("%-30s%12s%12s%9s%8s%6s%12s"
          % ("font", "before", "after", "saved", "glyphs", "miss", "gb2312-hanzi"))
    for r in rows:
        saved = (1 - r["after"] / float(r["before"])) * 100
        hc, ht = r.get("hanzi", (0, 0))
        print("%-30s%12s%12s%8.1f%%%8d%6d%12s"
              % (r["name"], format(r["before"], ","), format(r["after"], ","),
                 saved, r["glyphs"], r["missing"],
                 "%d/%d" % (hc, ht) if ht else "-"))

    if rows:
        tb = sum(r["before"] for r in rows)
        ta = sum(r["after"] for r in rows)
        print("-" * 78)
        print("%-30s%12s%12s%8.1f%%"
              % ("TOTAL", format(tb, ","), format(ta, ","), (1 - ta / float(tb)) * 100))
        print("%-30s%12.2f%12.2f   MiB"
              % ("", tb / 1048576.0, ta / 1048576.0))
        print("%-30s%12.2f%12.2f   MB (decimal)"
              % ("", tb / 1e6, ta / 1e6))

    if failures:
        print("\nFAILURES:")
        for f in failures:
            print("  - %s" % f)
        return 1

    print("\nOK: all fonts valid, smaller, and 100% math-sample coverage.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
