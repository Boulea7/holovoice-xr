#!/usr/bin/env python3
"""Unit tests for store/validate_store.py (partition D acceptance checker).

Runs with the standard library only:

    python3 -m unittest store.test_validate_store -v
    # or directly:
    python3 store/test_validate_store.py
"""

from __future__ import annotations

import importlib.util
import struct
import tempfile
import unittest
import zlib
from pathlib import Path

_HERE = Path(__file__).resolve().parent
_SPEC = importlib.util.spec_from_file_location("validate_store", _HERE / "validate_store.py")
vs = importlib.util.module_from_spec(_SPEC)
assert _SPEC.loader is not None
_SPEC.loader.exec_module(vs)


def make_png(path: Path, width: int, height: int) -> None:
    """Write a minimal valid 8-bit RGB PNG with a solid color."""
    raw = b"".join(b"\x00" + b"\x80\x80\x80" * width for _ in range(height))
    compressed = zlib.compress(raw, 9)

    def chunk(ctype: bytes, data: bytes) -> bytes:
        return (
            struct.pack(">I", len(data))
            + ctype
            + data
            + struct.pack(">I", zlib.crc32(ctype + data) & 0xFFFFFFFF)
        )

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    path.write_bytes(
        vs.PNG_SIGNATURE + chunk(b"IHDR", ihdr) + chunk(b"IDAT", compressed) + chunk(b"IEND", b"")
    )


LISTING_ZH = """# zh
| 键 key | 字段 | 内容 value |
| --- | --- | --- |
| `app_name` | 名称 | HoloVoice XR |
| `subtitle` | 副标题 | 空间字幕 |
| `privacy_url` | 隐私 | https://example.com/p |
"""

LISTING_EN = """# en
| Key | Field | Value |
| --- | --- | --- |
| `app_name` | Name | HoloVoice XR |
| `subtitle` | Tagline | Spatial captions |
| `privacy_url` | Privacy | https://example.com/p |
"""

PRIVACY_TEXT = """# Privacy
## 中文
### 数据类别
我们处理麦克风音频、字幕文本、声纹向量与相机数据。
权限包括麦克风、相机。数据路径分端侧、局域网与云端。
声纹可查看与删除，导出 SRT，模型许可见文档，联系邮箱占位。
## English
### Data categories
We process microphone audio, captions, Voiceprint vectors and camera data.
Permissions include Microphone and Camera. Paths: On-device, LAN and Cloud.
You can delete voiceprints and Export SRT; License notes and Contact email.
"""


class ListingCheckTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        (self.root / "store").mkdir()

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def _write_listings(self, zh: str = LISTING_ZH, en: str = LISTING_EN) -> None:
        (self.root / "store" / "listing.zh-CN.md").write_text(zh, encoding="utf-8")
        (self.root / "store" / "listing.en.md").write_text(en, encoding="utf-8")

    def test_extract_field_keys(self) -> None:
        keys = vs.extract_field_keys(LISTING_ZH)
        self.assertEqual(keys, ["app_name", "subtitle", "privacy_url"])

    def test_parity_passes_for_matching_keys(self) -> None:
        self._write_listings()
        # The required-key list is larger than the fixture; only parity is
        # exercised here, so assert no parity errors (missing-required is
        # covered against the real drafts in RealDraftTests).
        errors = [e for e in vs.check_listings(self.root) if "only in" in e or "duplicate" in e]
        self.assertEqual(errors, [])

    def test_parity_detects_key_only_in_one_language(self) -> None:
        en = LISTING_EN.replace("| `privacy_url` | Privacy | https://example.com/p |", "")
        self._write_listings(en=en)
        errors = vs.check_listings(self.root)
        self.assertTrue(any("keys only in zh-CN" in e and "privacy_url" in e for e in errors), errors)

    def test_duplicate_keys_detected(self) -> None:
        zh = LISTING_ZH + "| `app_name` | 重复 | X |\n"
        self._write_listings(zh=zh)
        errors = vs.check_listings(self.root)
        self.assertTrue(any("duplicate field keys" in e for e in errors), errors)


class PrivacyCheckTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        (self.root / "docs").mkdir()

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_privacy_topics_pass(self) -> None:
        (self.root / "docs" / "PRIVACY.md").write_text(PRIVACY_TEXT, encoding="utf-8")
        self.assertEqual(vs.check_privacy(self.root), [])

    def test_privacy_missing_english_section(self) -> None:
        (self.root / "docs" / "PRIVACY.md").write_text("# only zh\n## 中文\n数据类别 权限 端侧 局域网 云端 声纹 删除 导出 许可 联系\n", encoding="utf-8")
        errors = vs.check_privacy(self.root)
        self.assertTrue(any("## English" in e for e in errors), errors)

    def test_privacy_missing_topic_marker(self) -> None:
        text = PRIVACY_TEXT.replace("许可见文档", "license notes")
        (self.root / "docs" / "PRIVACY.md").write_text(text, encoding="utf-8")
        errors = vs.check_privacy(self.root)
        self.assertTrue(any("许可" in e for e in errors), errors)


class AssetCheckTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        (self.root / "store").mkdir()
        (self.root / "assets").mkdir()

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def _manifest(self, rows: str) -> Path:
        path = self.root / "store" / "ASSET_MANIFEST.md"
        path.write_text(
            "# Manifest\n\n| id | path | size | status |\n| --- | --- | --- | --- |\n" + rows,
            encoding="utf-8",
        )
        return path

    def test_png_dimensions(self) -> None:
        img = self.root / "a.png"
        make_png(img, 2560, 1440)
        self.assertEqual(vs.png_dimensions(img), (2560, 1440))
        self.assertIsNone(vs.png_dimensions(self.root / "missing.png"))

    def test_manifest_parse(self) -> None:
        self._manifest("| `detail-01-pairing` | `assets/d1.png` | 2560x1440 | ready |\n")
        rows = vs.parse_asset_manifest((self.root / "store" / "ASSET_MANIFEST.md").read_text())
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["id"], "detail-01-pairing")
        self.assertEqual((rows[0]["width"], rows[0]["height"]), (2560, 1440))
        self.assertEqual(rows[0]["status"], "ready")

    def test_ready_asset_wrong_dimensions_fails(self) -> None:
        make_png(self.root / "assets" / "d1.png", 1024, 1024)
        self._manifest("| `detail-01-pairing` | `assets/d1.png` | 2560x1440 | ready |\n")
        errors = vs.check_assets(self.root)
        self.assertTrue(any("dimensions" in e for e in errors), errors)

    def test_ready_asset_missing_fails(self) -> None:
        self._manifest("| `detail-01-pairing` | `assets/nope.png` | 2560x1440 | ready |\n")
        errors = vs.check_assets(self.root)
        self.assertTrue(any("marked ready but missing" in e for e in errors), errors)

    def test_pending_asset_ok_without_strict(self) -> None:
        self._manifest("| `detail-01-pairing` | `assets/d1.png` | 2560x1440 | pending |\n")
        # Six detail rows are required; add five more pending rows.
        extra = "".join(
            f"| `detail-0{i}` | `assets/d{i}.png` | 2560x1440 | pending |\n"
            for i in range(2, 7)
        )
        self._manifest(
            "| `detail-01-pairing` | `assets/d1.png` | 2560x1440 | pending |\n" + extra
        )
        self.assertEqual(vs.check_assets(self.root, strict=False), [])

    def test_strict_requires_pending_asset(self) -> None:
        self._manifest("| `detail-01-pairing` | `assets/d1.png` | 2560x1440 | pending |\n")
        errors = vs.check_assets(self.root, strict=True)
        self.assertTrue(any("--strict requires" in e for e in errors), errors)

    def test_missing_manifest_non_strict_is_skip(self) -> None:
        self.assertEqual(vs.check_assets(self.root, strict=False), [])
        errors = vs.check_assets(self.root, strict=True)
        self.assertTrue(any("ASSET_MANIFEST.md" in e for e in errors), errors)


class LinkCheckTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        (self.root / "docs").mkdir()

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_nested_badge_outer_link_resolved(self) -> None:
        (self.root / "README.md").write_text(
            "[![Badge](https://example.com/b.svg)](./docs/PRIVACY.md)\n", encoding="utf-8"
        )
        (self.root / "docs" / "PRIVACY.md").write_text("privacy", encoding="utf-8")
        self.assertEqual(vs.check_links(self.root), [])

    def test_broken_relative_link_detected(self) -> None:
        (self.root / "docs" / "kit.md").write_text("[x](../missing.md)\n", encoding="utf-8")
        errors = vs.check_links(self.root)
        self.assertEqual(len(errors), 1)
        self.assertIn("broken local link -> ../missing.md", errors[0])

    def test_links_inside_code_fences_ignored(self) -> None:
        # Badge embed snippets use repo-root-relative paths inside a fence.
        (self.root / "docs" / "kit.md").write_text(
            "## Badges\n\n```markdown\n[![x](https://e/b.svg)](LICENSE)\n"
            "[plain](android/vibelab.yaml)\n```\n\n[real](./PRIVACY.md)\n",
            encoding="utf-8",
        )
        (self.root / "docs" / "PRIVACY.md").write_text("privacy", encoding="utf-8")
        self.assertEqual(vs.check_links(self.root), [])

    def test_mask_code_spans_preserves_newlines(self) -> None:
        text = "line one\n`code` and [link](x.md)\nline three\n"
        masked = vs.mask_code_spans(text)
        self.assertEqual(masked.count("\n"), text.count("\n"))
        self.assertNotIn("code", masked)


class RealDraftTests(unittest.TestCase):
    """The committed D drafts must pass their own checker."""

    def test_real_listings_and_privacy_pass(self) -> None:
        root = vs.REPO_ROOT
        self.assertEqual(vs.check_listings(root), [], vs.check_listings(root))
        self.assertEqual(vs.check_privacy(root), [], vs.check_privacy(root))

    def test_validator_main_exits_zero(self) -> None:
        self.assertEqual(vs.main([]), 0)


if __name__ == "__main__":
    unittest.main(verbosity=2)
