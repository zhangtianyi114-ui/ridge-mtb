"""Contract tests for the store-only page. Writes only below this tool directory."""
import hashlib
from pathlib import Path
import re
import tempfile
import unittest
from unittest.mock import patch

import zipfile

import generate
from verify_apk import verify


class StoreGearTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(dir=generate.HERE)
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.out = self.root / "assets"

    def test_only_index_reproducible_without_source_changes(self):
        source = generate.SOURCE.parent

        def snapshots():
            return {file.name: (file.stat().st_mtime_ns, hashlib.sha256(file.read_bytes()).digest())
                    for file in source.iterdir() if file.is_file()}

        before = snapshots()
        self.out.mkdir()
        one = generate.generate(self.out)
        self.assertEqual(one, self.out / "gear/index.html")
        self.assertEqual(sorted(self.out.rglob("*")), [one.parent, one])
        self.assertTrue(generate.is_ours(one))
        timestamp = one.stat().st_mtime_ns
        self.assertEqual(generate.generate(self.out), one)
        self.assertEqual(one.stat().st_mtime_ns, timestamp)
        two = generate.generate(self.root / "another")
        self.assertEqual(one.read_bytes(), two.read_bytes())
        self.assertEqual(snapshots(), before)

    def test_generated_directory_can_be_updated(self):
        dest = generate.generate(self.out)
        previous = dest.read_bytes()
        new_source = self.root / "revision.html"
        new_source.write_text(generate.SOURCE.read_text().replace("推荐查看", "常用型号"))
        with patch.object(generate, "SOURCE", new_source):
            generate.generate(self.out)
        self.assertNotEqual(dest.read_bytes(), previous)
        self.assertTrue(generate.is_ours(dest))

    def test_refuse_source_directory_and_ambiguous_path(self):
        for out in (generate.SOURCE.parent, generate.SOURCE.parent.parent,
                    generate.SOURCE.parent / "new", self.out / ".." / "new"):
            with self.subTest(out=out), self.assertRaises(generate.BuildError):
                generate.target_path(out)

    def test_refuse_unknown_or_edited_output(self):
        dest = self.out / "gear/index.html"
        dest.parent.mkdir(parents=True)
        for data in (b"unrelated", generate.render().replace(b"RIDGE", b"WRONG", 1)):
            dest.write_bytes(data)
            with self.assertRaises(generate.BuildError):
                generate.generate(self.out)
            self.assertEqual(dest.read_bytes(), data)
        dest.write_bytes(generate.render())
        for folder in (self.out, dest.parent):
            extra = folder / "foreign.bin"
            extra.write_bytes(b"untouched")
            with self.assertRaises(generate.BuildError):
                generate.generate(self.out)
            self.assertEqual(extra.read_bytes(), b"untouched")
            extra.unlink()

    def test_refuse_symlinks_at_every_level(self):
        real = generate.generate(self.root / "real")
        for path, target in ((self.out, real.parent.parent),
                             (self.out / "gear", real.parent),
                             (self.out / "gear/index.html", real)):
            path.parent.mkdir(parents=True, exist_ok=True)
            path.symlink_to(target)
            with self.subTest(path=path), self.assertRaises(generate.BuildError):
                generate.generate(self.out)
            path.unlink()
        (self.root / "link").symlink_to(self.out)
        with self.assertRaises(generate.BuildError):
            generate.generate(self.root / "link/child")

    def test_no_bundled_or_external_photos_or_manual_pages(self):
        html = generate.render().decode()
        source = generate.Page(generate.SOURCE.read_text())
        for filename in source.read_json("imagePaths").values():
            self.assertNotIn(filename, html)
        self.assertEqual(generate.Page(html).read_json("catalog"),
                         [{k: v for k, v in x.items() if k != "imgs"}
                          for x in source.read_json("catalog")])
        self.assertEqual(generate.Page(html).read_json("data"), source.read_json("data"))
        self.assertNotIn("const manual=", html)
        self.assertIn("const shimanoUrl=", html)
        self.assertIn("img-src data:", html)
        self.assertEqual(len(re.findall("<img", html, re.I)), 1)
        self.assertIn("alt=\"我的单车\"", html)
        self.assertIn("联网打开", html)

    def test_apk_asset_contract_on_synthetic_zip(self):
        expected = generate.render()
        apk = self.root / "fixture.zip"
        key = "assets/gear/index.html"
        for extra in ("assets/gear/guide-01.jpg", "assets/gear/serial-2.jpg",
                      "assets/gear/part.webp", "assets/gear-sources.json", "assets/gear/INDEX.HTML",
                      "outdated", "missing", ""):
            with self.subTest(extra=extra):
                with zipfile.ZipFile(apk, "w") as archive:
                    archive.writestr("assets/other.txt", "fixture")
                    if extra != "missing":
                        archive.writestr(key, expected if extra != "outdated" else b"wrong")
                    if extra.startswith("assets/"):
                        archive.writestr(extra, b"image")
                if extra:
                    with self.assertRaises(generate.BuildError):
                        verify(apk)
                else:
                    self.assertEqual(verify(apk), hashlib.sha256(expected).hexdigest())

    def test_unexpected_content_and_missing_anchors_fail_closed(self):
        html = generate.render().decode()
        for bad in ("brand.WEBP", "background: url(art)", "data:image/jpeg;base64,abc",
                    "/manual/1", '<img src="local">', "https://unknown.example/"):
            with self.subTest(bad=bad), self.assertRaises(generate.BuildError):
                generate.validate(html + bad)
        edited = self.root / "changed.html"
        edited.write_text(generate.SOURCE.read_text().replace("function hero(garage=false)", "function newHero()"))
        with patch.object(generate, "SOURCE", edited), self.assertRaises(generate.BuildError):
            generate.generate(self.out)
        self.assertFalse(self.out.exists())


if __name__ == "__main__":
    unittest.main()
