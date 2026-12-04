#!/usr/bin/env python3
"""Partition D acceptance validator for HoloVoice XR docs and store drafts.

Stdlib-only checker used by the D partition tasks:

* T07: bilingual store-listing field-key parity and privacy-policy coverage.
* T08: store asset manifest dimensions/count validation (see check_assets).
* T28: strict local Markdown link resolution (including nested badge links).

Run from the repository root:

    python3 store/validate_store.py            # all applicable checks
    python3 store/validate_store.py --strict   # also require pending T08 assets

Exit code is 0 when every check passes, 1 otherwise.
"""

from __future__ import annotations

import argparse
import os
import re
import struct
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent

LISTING_ZH = REPO_ROOT / "store" / "listing.zh-CN.md"
LISTING_EN = REPO_ROOT / "store" / "listing.en.md"
PRIVACY_MD = REPO_ROOT / "docs" / "PRIVACY.md"
ASSET_MANIFEST = REPO_ROOT / "store" / "ASSET_MANIFEST.md"

# Field keys that must exist in BOTH store listing drafts.
REQUIRED_LISTING_KEYS = [
    "app_name",
    "subtitle",
    "short_description",
    "full_description",
    "keywords",
    "category",
    "pricing",
    "privacy_url",
    "support_url",
    "repository_url",
    "contact_email",
    "operator_name",
    "permission_summary",
    "data_collection_summary",
    "release_notes",
    "content_rating",
    "assets_required",
    "model_distribution_note",
]

# Topic markers that each language section of docs/PRIVACY.md must cover.
PRIVACY_TOPICS = {
    "zh": [
        "数据类别",
        "权限",
        "端侧",
        "局域网",
        "云端",
        "声纹",
        "删除",
        "导出",
        "许可",
        "联系",
    ],
    "en": [
        "Data categories",
        "Permissions",
        "On-device",
        "LAN",
        "Cloud",
        "Voiceprint",
        "delete",
        "Export",
        "License",
        "Contact",
    ],
}

FIELD_ROW_RE = re.compile(r"^\|\s*`([a-z0-9_]+)`\s*\|", re.MULTILINE)
# Every Markdown link destination, including the outer link of
# [![alt](image-url)](link-url) badge constructions.
LINK_TARGET_RE = re.compile(r"\]\(([^)]+)\)")
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


def extract_field_keys(text: str) -> list[str]:
    """Return the backticked snake_case keys declared in a field table."""
    return FIELD_ROW_RE.findall(text)


def split_privacy_sections(text: str) -> dict[str, str]:
    """Split PRIVACY.md into the Chinese and English body sections."""
    zh_start = text.find("## 中文")
    en_start = text.find("## English")
    sections: dict[str, str] = {}
    if zh_start >= 0:
        sections["zh"] = text[zh_start : en_start if en_start > zh_start else len(text)]
    if en_start >= 0:
        sections["en"] = text[en_start:]
    return sections


def png_dimensions(path: Path) -> tuple[int, int] | None:
    """Read (width, height) from a PNG IHDR without third-party dependencies."""
    try:
        data = path.read_bytes()
    except OSError:
        return None
    if data[:8] != PNG_SIGNATURE or len(data) < 24:
        return None
    if data[12:16] != b"IHDR":
        return None
    width, height = struct.unpack(">II", data[16:24])
    return width, height


def check_listings(root: Path) -> list[str]:
    errors: list[str] = []
    zh_path = root / "store" / "listing.zh-CN.md"
    en_path = root / "store" / "listing.en.md"
    if not zh_path.is_file():
        return [f"missing {zh_path.relative_to(root)}"]
    if not en_path.is_file():
        return [f"missing {en_path.relative_to(root)}"]
    zh_keys = extract_field_keys(zh_path.read_text(encoding="utf-8"))
    en_keys = extract_field_keys(en_path.read_text(encoding="utf-8"))
    zh_set, en_set = set(zh_keys), set(en_keys)
    for key in REQUIRED_LISTING_KEYS:
        if key not in zh_set:
            errors.append(f"listing.zh-CN.md missing required field key `{key}`")
        if key not in en_set:
            errors.append(f"listing.en.md missing required field key `{key}`")
    missing_in_en = sorted(zh_set - en_set)
    missing_in_zh = sorted(en_set - zh_set)
    if missing_in_en:
        errors.append(f"keys only in zh-CN listing: {', '.join(missing_in_en)}")
    if missing_in_zh:
        errors.append(f"keys only in en listing: {', '.join(missing_in_zh)}")
    if len(zh_keys) != len(zh_set):
        errors.append("listing.zh-CN.md has duplicate field keys")
    if len(en_keys) != len(en_set):
        errors.append("listing.en.md has duplicate field keys")
    return errors


def check_privacy(root: Path) -> list[str]:
    errors: list[str] = []
    path = root / "docs" / "PRIVACY.md"
    if not path.is_file():
        return [f"missing {path.relative_to(root)}"]
    text = path.read_text(encoding="utf-8")
    sections = split_privacy_sections(text)
    if "zh" not in sections:
        errors.append("docs/PRIVACY.md missing '## 中文' section")
    if "en" not in sections:
        errors.append("docs/PRIVACY.md missing '## English' section")
    for lang, markers in PRIVACY_TOPICS.items():
        body = sections.get(lang, "")
        body_folded = body.casefold()
        for marker in markers:
            if marker.casefold() not in body_folded:
                errors.append(f"PRIVACY.md {lang} section missing topic marker: {marker!r}")
    # Placeholder discipline: the draft must keep its replacement markers visible
    # until the operator finalizes; this is informational, not a failure.
    return errors


def iter_markdown_files(root: Path):
    yield root / "README.md"
    for dirname in ("docs", "skills", "store"):
        base = root / dirname
        if not base.is_dir():
            continue
        for path in sorted(base.rglob("*.md")):
            yield path


def mask_code_spans(text: str) -> str:
    """Replace code-fence and inline-code characters with spaces.

    Newlines are preserved so line numbers from later regex scans stay
    accurate. Links inside fenced snippets (e.g. badge embed examples that
    use repository-root-relative paths meant for README) are not real
    document links and must not be checked.
    """
    chars = list(text)
    fence_re = re.compile(r"(`{3,}|~{3,})[^\n]*\n.*?\1", re.DOTALL)
    for match in fence_re.finditer(text):
        for i in range(match.start(), match.end()):
            if chars[i] != "\n":
                chars[i] = " "
    masked = "".join(chars)
    for match in re.finditer(r"`[^`\n]+`", masked):
        for i in range(match.start(), match.end()):
            if chars[i] != "\n":
                chars[i] = " "
    return "".join(chars)


def check_links(root: Path) -> list[str]:
    """Resolve every local Markdown link target, including nested badge links."""
    errors: list[str] = []
    for path in iter_markdown_files(root):
        if not path.is_file():
            continue
        text = path.read_text(encoding="utf-8")
        scan_text = mask_code_spans(text)
        for match in LINK_TARGET_RE.finditer(scan_text):
            target = match.group(1).strip()
            if target.startswith(("http://", "https://", "mailto:", "#")):
                continue
            rel = target.split("#", 1)[0]
            if not rel:
                continue
            resolved = Path(os.path.normpath(str(path.parent / rel)))
            if not resolved.exists():
                line = text.count("\n", 0, match.start()) + 1
                errors.append(
                    f"{path.relative_to(root)}:{line}: broken local link -> {target}"
                )
    return errors


MANIFEST_ROW_RE = re.compile(
    r"^\|\s*`?(?P<id>[a-z0-9-]+)`?\s*\|"
    r"\s*(?P<path>[^|]+?)\s*\|"
    r"\s*(?P<width>\d+)x(?P<height>\d+)\s*\|"
    r"\s*(?P<status>ready|pending)\s*\|",
    re.MULTILINE,
)


def parse_asset_manifest(text: str) -> list[dict]:
    rows = []
    for match in MANIFEST_ROW_RE.finditer(text):
        rows.append(
            {
                "id": match.group("id"),
                "path": match.group("path").strip().strip("`"),
                "width": int(match.group("width")),
                "height": int(match.group("height")),
                "status": match.group("status"),
            }
        )
    return rows


def check_assets(root: Path, strict: bool = False) -> list[str]:
    """Validate manifest-declared images: existence, PNG signature and size."""
    errors: list[str] = []
    manifest = root / "store" / "ASSET_MANIFEST.md"
    if not manifest.is_file():
        return ["missing store/ASSET_MANIFEST.md (T08 deliverable)"] if strict else []
    rows = parse_asset_manifest(manifest.read_text(encoding="utf-8"))
    if not rows:
        return ["ASSET_MANIFEST.md declares no asset rows"]
    detail_rows = [r for r in rows if r["id"].startswith("detail-")]
    if len(detail_rows) < 6:
        errors.append(f"ASSET_MANIFEST.md must declare at least 6 detail images, found {len(detail_rows)}")
    for row in rows:
        asset_path = root / row["path"]
        if row["status"] == "pending":
            if strict and not asset_path.exists():
                errors.append(f"asset {row['id']} is pending but --strict requires {row['path']}")
            continue
        if not asset_path.is_file():
            errors.append(f"asset {row['id']} marked ready but missing: {row['path']}")
            continue
        dims = png_dimensions(asset_path)
        if dims is None:
            errors.append(f"asset {row['id']} is not a readable PNG: {row['path']}")
            continue
        if dims != (row["width"], row["height"]):
            errors.append(
                f"asset {row['id']} dimensions {dims[0]}x{dims[1]} "
                f"do not match manifest {row['width']}x{row['height']}"
            )
    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", default=str(REPO_ROOT), help="repository root")
    parser.add_argument(
        "--strict",
        action="store_true",
        help="require every manifest asset (including T06 captures) to exist",
    )
    parser.add_argument(
        "--links",
        action="store_true",
        help="also run the strict whole-repository Markdown link check (T28)",
    )
    args = parser.parse_args(argv)
    root = Path(args.root).resolve()

    checks = [
        ("store listing bilingual keys", check_listings(root)),
        ("privacy policy coverage", check_privacy(root)),
        ("asset manifest dimensions/count", check_assets(root, strict=args.strict)),
    ]
    if args.links:
        checks.append(("strict Markdown links", check_links(root)))

    failed = False
    for label, errors in checks:
        if errors:
            failed = True
            print(f"[FAIL] {label}:", file=sys.stderr)
            for error in errors:
                print(f"  - {error}", file=sys.stderr)
        else:
            print(f"[OK] {label}")
    if failed:
        print("\nstore validation failed.", file=sys.stderr)
        return 1
    print("store validation passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
