#!/usr/bin/env python3
"""Read-only check of the gear files in a store APK. No signing or installation."""
import argparse
import hashlib
from pathlib import Path
import zipfile

from generate import BuildError, render


def verify(apk: Path) -> str:
    expected = render()
    key = "assets/gear/index.html"
    with zipfile.ZipFile(apk) as archive:
        gear = [
            item for item in archive.infolist()
            if not item.is_dir() and (
                item.filename.lower().startswith("assets/gear/")
                or item.filename.lower() == "assets/gear-sources.json"
            )
        ]
        if [item.filename for item in gear] != [key]:
            raise BuildError(f"商店包应仅含 {key}，当前装备相关文件数为 {len(gear)}")
        if gear[0].file_size != len(expected) or archive.read(gear[0]) != expected:
            raise BuildError("商店包装备页与本地生成结果不同，请核对源码或生成任务")
    return hashlib.sha256(expected).hexdigest()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    try:
        print("装备页核对通过，页面 SHA-256", verify(parser.parse_args().apk))
    except (OSError, zipfile.BadZipFile, BuildError) as error:
        parser.error(str(error))
