"""Run from RIDGE-Android with python3 -m unittest discover -s tools -p test_check_delivery.py."""

import io
import json
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

import check_delivery as cd


def sample(channel="preview", code=17, name="0.8.0", cert=cd.PREVIEW_CERT, dn="CN=company"):
    manifest = (f"package: name='cn.ridge.mtb' versionCode='{code}' versionName='{name}'\n"
                "minSdkVersion:'26'\ntargetSdkVersion:'36'\n")
    build = "preview" if channel == "preview" else "release"
    fields = dict(APPLICATION_ID="cn.ridge.mtb", VERSION_NAME=name, VERSION_CODE=hex(code),
                  BUILD_TYPE=build, DISTRIBUTION=channel, DEBUG="false", MAPBOX_AVAILABLE="true",
                  PREVIEW_WEATHER="true", FUSION_SCHEME="FA123456789")
    config = "\n".join(f'.field public static final {k}:Ljava/lang/String; = "{v}"' for k, v in fields.items())
    verify = ("Verified using v2 scheme (APK Signature Scheme v2): true\nNumber of signers: 1\n"
              f"Signer #1 certificate DN: {dn}\nSigner #1 certificate SHA-256 digest: {cert}\n")
    return manifest, config, verify


def elf(arm64, align, va=0):
    data = bytearray(256)
    data[:6] = b"\x7fELF" + (b"\x02" if arm64 else b"\x01") + b"\x01"
    struct.pack_into("<H", data, 18, 183 if arm64 else 40)
    if arm64:
        struct.pack_into("<Q", data, 32, 64)
        struct.pack_into("<HH", data, 54, 56, 1)
        struct.pack_into("<IIQQQQQQ", data, 64, 1, 0, 0, va, 256, 128, 128, align)
    else:
        struct.pack_into("<I", data, 28, 52)
        struct.pack_into("<HH", data, 42, 32, 1)
        struct.pack_into("<IIIIIIII", data, 52, 1, 0, va, 256, 128, 128, 0, align)
    return data


def create_zip(path, padded=True, arm64_alignment=cd.PAGE):
    with zipfile.ZipFile(path, "w") as archive:
        for abi, alignment in [("arm64-v8a", arm64_alignment), ("armeabi-v7a", 4096)]:
            entry = zipfile.ZipInfo(f"lib/{abi}/libtest.so")
            size = -(archive.fp.tell() + 30 + len(entry.filename)) % cd.PAGE
            if padded:
                entry.extra = struct.pack("<HH", 0xa123, size-4) + bytes(size-4)
            archive.writestr(entry, elf(abi == "arm64-v8a", alignment))


class DeliveryTest(unittest.TestCase):
    def setUp(self):
        self.current = cd.metadata(*sample(), previous=False)
        self.old = cd.metadata(*sample(code=16, name="0.7.0"), previous=True)

    def test_separate_lab_package(self):
        manifest, config, sig = sample(code=20, name="0.11.0")
        with self.assertRaises(ValueError):
            cd.metadata(manifest, config, sig, False)
        lab = cd.metadata(manifest.replace(cd.PACKAGE, cd.PACKAGE + ".lab"),
                          config.replace(cd.PACKAGE, cd.PACKAGE + ".lab"), sig, False)
        self.assertEqual(cd.update_fields(lab)["url"], "")
        with self.assertRaises(ValueError):
            cd.identity(lab, "preview", self.old)
        with self.assertRaises(ValueError):
            cd.update_fields(lab, url="https://trails.maplezhang.top/releases/ridge-20.apk")

    def test_network_preview_requires_pinned_path_and_distinct_package(self):
        manifest, config, sig = sample(code=21, name="0.11.1")
        package = cd.PACKAGE + ".lab.net"
        manifest = manifest.replace(cd.PACKAGE, package)
        config = config.replace(cd.PACKAGE, package).replace("FA123456789", "")
        config += '\n.field public static final DEVICE_LAB:Z = true'
        config += '\n.field public static final API_ORIGIN:Ljava/lang/String; = "https://trails.maplezhang.top/ridge-lab"'
        lab = cd.metadata(manifest, config, sig, False)
        self.assertEqual(cd.update_fields(lab)["url"], "")
        for altered in (config.replace("/ridge-lab", ""), config.replace("preview", "play"),
                        config.replace("DEVICE_LAB:Z = true", "DEVICE_LAB:Z = false")):
            with self.assertRaises(ValueError):
                cd.metadata(manifest, altered, sig, False)

    def test_previous_without_channel(self):
        m, cfg, sig = sample(code=16, name="0.7.0")
        cfg = "\n".join(row for row in cfg.splitlines() if "DISTRIBUTION" not in row)
        old = cd.metadata(m, cfg, sig, True)
        self.assertTrue(old["legacyChannel"])
        cd.identity(self.current, "preview", old)
        with self.assertRaises(ValueError):
            cd.metadata(m, cfg, sig, False)
        with self.assertRaises(ValueError):
            cd.metadata(m, cfg, sig.replace(cd.PREVIEW_CERT, "1"*64), True)

    def test_no_store_debug_signing(self):
        for channel in ("china", "play"):
            with self.assertRaises(ValueError):
                cd.metadata(*sample(channel=channel), previous=False)
            with self.assertRaises(ValueError):
                cd.metadata(*sample(channel=channel, cert="1"*64, dn="CN=Android Debug"), previous=False)
            store = cd.metadata(*sample(channel=channel, cert="1"*64), previous=False)
            with self.assertRaises(ValueError):
                cd.identity(store, channel)
            cd.identity(store, channel, pin=":".join(["11"] * 32))

    def test_reject_bad_manifest_and_signature(self):
        m, cfg, sig = sample()
        for manifest in [m+"application-debuggable\n", m.replace("cn.ridge.mtb", "org.other"),
                         m.replace("0.8.0", "0.8.1"), m.replace("17", "18")]:
            with self.assertRaises(ValueError):
                cd.metadata(manifest, cfg, sig, False)
        with self.assertRaises(ValueError):
            cd.metadata(m, cfg, sig.replace("true", "false"), False)

    def test_different_channel_signer_or_downgrade(self):
        for change in (dict(channel="china"), dict(code=17), dict(code=18),
                       dict(package="org.other"), dict(certificate="f"*64)):
            with self.assertRaises(ValueError):
                cd.identity(self.current, "preview", {**self.old, **change})

    def test_accepted_and_invalid_urls(self):
        preview = cd.update_fields(self.current)
        self.assertEqual(preview["url"], "https://trails.maplezhang.top/releases/ridge-17.apk")
        china = dict(self.current, channel="china")
        self.assertEqual(cd.update_fields(china)["url"], "")
        valid = "https://appgallery.huawei.com/app/C123456"
        self.assertEqual(cd.update_fields(china, url=valid)["url"], valid)
        play = dict(self.current, channel="play")
        self.assertEqual(cd.update_fields(play)["url"], cd.PLAY_URL)
        for target, url in [(china, valid+"?next=free"), (china, preview["url"]), (china, valid+"0"*20),
                            (self.current, preview["url"].replace("17", "16")), (play, valid)]:
            with self.assertRaises(ValueError):
                cd.update_fields(target, url=url)
        with self.assertRaises(ValueError):
            cd.update_fields(china, minimum=1)

    def test_console_boundaries(self):
        cd.update_fields(self.current, minimum=17, notes="🌲"*600)
        for note in ("🐦"*601, "\u0000", "\u202E", "\u2066", "\ufffd", "\t"):
            with self.assertRaises(ValueError):
                cd.update_fields(self.current, notes=note)
        for fields in (dict(code=0), dict(code=2100000001), dict(name="1.02.3"), dict(name="1.2.3-beta")):
            with self.assertRaises(ValueError):
                cd.update_fields(dict(self.current, **fields))

    def test_elf_invalid_headers(self):
        for data in (bytes(64), elf(False, cd.PAGE), elf(True, cd.PAGE, 1), elf(True, 12345)):
            with self.assertRaises(ValueError):
                cd.elf_alignment(io.BytesIO(data), len(data), "arm64-v8a")

    def test_zip_and_elf_offsets(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root) / "package.apk"
            create_zip(path)
            self.assertEqual([lib["alignment"] for lib in cd.native_libraries(path, False)], [cd.PAGE, 4096])
            with self.assertRaisesRegex(ValueError, "ELF"):
                cd.native_libraries(path, True)
            create_zip(path, padded=False)
            with self.assertRaisesRegex(ValueError, "ZIP"):
                cd.native_libraries(path, False)
            create_zip(path, arm64_alignment=4096)
            with self.assertRaisesRegex(ValueError, "ELF"):
                cd.native_libraries(path, False)

    def test_staging_is_local_and_never_overwrites(self):
        with tempfile.TemporaryDirectory() as root:
            target = Path(root) / "new"
            path = Path(root) / "original.apk"
            create_zip(path)
            digest = cd.sha256(path)
            result = dict(apk=dict(self.current, sha256=digest), previous=self.old,
                          update=cd.update_fields(self.current), libraries=cd.native_libraries(path, False),
                          filename="ridge-17.apk")
            cd.stage(target, path, result)
            self.assertEqual(json.loads((target/"delivery.json").read_text()), result)
            self.assertEqual(cd.sha256(target/"ridge-17.apk"), digest)
            with self.assertRaises(ValueError):
                cd.stage(target, path, result)
            changed = Path(root)/"changed"
            path.write_bytes(b"changed")
            with self.assertRaises(ValueError):
                cd.stage(changed, path, result)
            self.assertFalse(changed.exists())


if __name__ == "__main__":
    unittest.main()
