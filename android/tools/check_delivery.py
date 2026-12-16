#!/usr/bin/env python3
"""Offline RIDGE APK checks. Requires Python 3.10+, Android Build Tools 35+ and apkanalyzer.

Example (in RIDGE-Android):
python3 tools/check_delivery.py app/build/outputs/apk/preview/app-preview.apk \
  --channel preview --previous ../RIDGE-0.7.0-验收/RIDGE-0.7.0.apk
No signing key, Gradle, phone or network access is required.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile


PACKAGE = "cn.ridge.mtb"
PAGE = 16384
# Public certificate fingerprint of the 0.7.0 preview, never accepted in a store build.
PREVIEW_CERT = "d9e65458dd21367ddfc56718b79b4f7b4db6fba78281fa4f90cbf85a8f7a0642"
VERSION = re.compile(r"(?:0|[1-9][0-9]{0,3})(?:\.(?:0|[1-9][0-9]{0,3})){2}")
PLAY_URL = "https://play.google.com/store/apps/details?id=cn.ridge.mtb"
GALLERY = re.compile(r"https://appgallery\.huawei\.com/app/C[0-9]{1,20}")
INVALID = re.compile(r"[\x00-\x09\x0b-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069\ud800-\udfff\ufffd]")
ABI = {"arm64-v8a": (64, 183), "x86_64": (64, 62), "armeabi-v7a": (32, 40), "x86": (32, 3)}
CHANNELS = {"preview": "预览版", "china": "国内版", "play": "Google Play"}


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def sha256(path):
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def fingerprint(value):
    value = value.lower().replace(":", "")
    require(re.fullmatch("[0-9a-f]{64}", value), "请输入完整的 SHA-256 指纹")
    return value


def sdk_tools(sdk):
    root = Path(sdk or os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or
                Path.home() / "Android/Sdk").expanduser()
    versions = sorted((p for p in (root / "build-tools").glob("*")
                       if re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", p.name)
                       and int(p.name.split(".")[0]) >= 35),
                      key=lambda p: tuple(map(int, p.name.split("."))), reverse=True)
    analyzer = root / "cmdline-tools/latest/bin/apkanalyzer"
    require(analyzer.is_file(), f"缺少 {analyzer}，请检查 --sdk 参数")
    for folder in versions:
        tools = {name: folder / name for name in ("aapt2", "apksigner", "zipalign")}
        if all(tool.is_file() for tool in tools.values()):
            return {**tools, "apkanalyzer": analyzer}
    raise ValueError("未找到完整的 Android Build Tools 35 或更高版本")


def run(tool, *args):
    result = subprocess.run([str(tool), *map(str, args)], capture_output=True, text=True,
                            encoding="utf-8", errors="replace", timeout=120)
    # Never print unrelated fields contained in the application's BuildConfig.
    require(result.returncode == 0, f"{tool.name} 校验未通过，请核对本地 APK 和 SDK 工具版本")
    return result.stdout


def extract(pattern, text, field):
    values = re.findall(pattern, text, re.M)
    require(len(values) == 1, f"缺少唯一的 {field}")
    return values[0]


def metadata(manifest, config, verified, previous):
    package, code, name = extract(
        r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'",
        manifest, "APK 版本")
    code = int(code)
    require(VERSION.fullmatch(name) and 1 <= code <= 2100000000, "版本名或版本号不符合管理台要求")
    require("application-debuggable" not in manifest, "APK 允许调试")
    require(" split='" not in manifest.splitlines()[0], "请提供可独立安装的完整 APK")
    require(re.search(r"^Verified using v[23](?:\.1)? scheme .*: true$", verified, re.M),
            "缺少有效的 APK v2 或 v3 签名")
    require(extract(r"^Number of signers: ([0-9]+)$", verified, "签名数量") == "1", "需要单一签名")
    cert = fingerprint(extract(r"^Signer #1 certificate SHA-256 digest: (\S+)$", verified, "签名证书"))
    dn = extract(r"^Signer #1 certificate DN: (.+)$", verified, "签名证书主题")
    fields = {}
    for key, raw in re.findall(r"^\.field public static final (\w+):\S+ = (.+)$", config, re.M):
        require(key not in fields, f"重复的 BuildConfig.{key}")
        fields[key] = raw.strip('"')
    require(fields.get("APPLICATION_ID") == package and fields.get("VERSION_NAME") == name and
            int(fields.get("VERSION_CODE", "-1"), 0) == code, "清单与 BuildConfig 包名或版本不符")
    require(fields.get("DEBUG") == "false", "不是非调试构建")
    build = fields.get("BUILD_TYPE")
    channel = fields.get("DISTRIBUTION")
    # The signed 0.7.0 baseline predates DISTRIBUTION. Never infer a channel
    # from an arbitrary filename, a generic debug build or a store package.
    legacy = (previous and channel is None and build == "preview" and code == 16 and
              name == "0.7.0" and cert == PREVIEW_CERT)
    if legacy:
        channel = "preview"
    require(channel in CHANNELS, "无法从 APK 确定发布渠道")
    expected = PACKAGE + ".lab" if channel == "preview" and code >= 18 else PACKAGE
    if fields.get("DEVICE_LAB") == "true":
        require(channel == "preview" and code >= 21 and
                fields.get("API_ORIGIN") == "https://trails.maplezhang.top/ridge-lab" and
                not fields.get("FUSION_SCHEME"), "联网内测包的渠道、隔离路径或登录方式不符")
        expected = PACKAGE + ".lab.net"
    require(package == expected, f"当前渠道应使用包名 {expected}")
    require(build == ("preview" if channel == "preview" else "release"), "渠道与构建类型不符")
    debug = cert == PREVIEW_CERT or "android debug" in dn.lower()
    if channel != "preview":
        require(not debug, "正式渠道禁止使用预览或 Android Debug 证书")
        require(bool(re.fullmatch("FA[0-9]{8,30}", fields.get("FUSION_SCHEME", ""))) and
                fields["FUSION_SCHEME"] != "FA000000009859002056", "正式版缺少独立的认证配置")
        require(fields.get("PREVIEW_WEATHER") == "true", "正式版未开启天气授权配置")
        require(fields.get("MAPBOX_AVAILABLE") == "true", "正式版未配置地图")
    return dict(package=package, code=code, name=name, channel=channel, build=build,
                legacyChannel=legacy, certificate=cert, debugCertificate=debug,
                minSdk=int(extract(r"^(?:minSdkVersion|sdkVersion):'([0-9]+)'", manifest, "minSdk")),
                targetSdk=int(extract(r"^targetSdkVersion:'([0-9]+)'", manifest, "targetSdk")))


def inspect_apk(path, tools, previous=False):
    require(path.is_file() and path.suffix.lower() == ".apk", "需要本地 APK 文件")
    digest = sha256(path)
    verified = run(tools["apksigner"], "verify", "--verbose", "--print-certs", path)
    manifest = run(tools["aapt2"], "dump", "badging", path)
    config = run(tools["apkanalyzer"], "dex", "code", "--class", PACKAGE + ".BuildConfig", path)
    item = metadata(manifest, config, verified, previous)
    require(sha256(path) == digest, "检测时 APK 发生变化，请在打包结束后重试")
    return dict(item, sha256=digest, size=path.stat().st_size)


def identity(current, channel, previous=None, pin=None):
    require(current["channel"] == channel, f"要求 {channel}，实际是 {current['channel']}")
    if previous:
        require(previous["channel"] == channel, "上轮 APK 来自其他渠道")
        require(previous["package"] == current["package"], "两轮 APK 包名不一致")
        require(previous["certificate"] == current["certificate"], "签名证书与上轮不一致")
        require(previous["code"] < current["code"], "版本号必须大于上轮")
    else:
        require(pin or channel == "preview", "正式渠道首发需要 --certificate 指定可信证书 SHA-256")
        pin = pin or PREVIEW_CERT
    if pin:
        require(current["certificate"] == fingerprint(pin), "签名与指定的可信证书不一致")


def elf_alignment(stream, size, abi):
    """Return minimum PT_LOAD alignment; validate offsets for both ELF classes."""
    header = stream.read(64)
    require(len(header) == 64 and header[:4] == b"\x7fELF" and header[5] == 1, "ELF 文件头无效")
    bits, machine = ABI[abi]
    is64 = bits == 64
    require(header[4] == (2 if is64 else 1) and struct.unpack_from("<H", header, 18)[0] == machine,
            "ELF 架构与目录不匹配")
    start = struct.unpack_from("<Q" if is64 else "<I", header, 32 if is64 else 28)[0]
    stride, count = struct.unpack_from("<HH", header, 54 if is64 else 42)
    require(stride == (56 if is64 else 32) and 1 <= count < 65535 and start + stride * count <= size,
            "ELF 程序头越界")
    stream.seek(start)
    alignments = []
    for _ in range(count):
        row = stream.read(stride)
        if struct.unpack_from("<I", row)[0] != 1:
            continue
        if is64:
            _, _, offset, vaddr, _, length, mem, align = struct.unpack("<IIQQQQQQ", row)
        else:
            _, offset, vaddr, _, length, mem, _, align = struct.unpack("<IIIIIIII", row)
        require(offset + length <= size and length <= mem, "ELF LOAD 段越界")
        require(align > 0 and align & (align-1) == 0 and (offset - vaddr) % align == 0,
                "ELF LOAD 段地址与文件偏移不匹配")
        alignments.append(align)
    require(alignments, "没有 ELF LOAD 段")
    return min(alignments)


def native_libraries(path, strict32):
    libraries = []
    with zipfile.ZipFile(path) as archive, path.open("rb") as file:
        require(len(archive.namelist()) == len(set(archive.namelist())), "APK 中有重名条目")
        for entry in archive.infolist():
            if not (entry.filename.startswith("lib/") and entry.filename.endswith(".so")):
                continue
            parts = entry.filename.split("/")
            require(len(parts) == 3 and parts[1] in ABI, f"未知的原生库架构 {entry.filename}")
            abi = parts[1]
            require(entry.compress_type == zipfile.ZIP_STORED, f"原生库已压缩，无法验证 ZIP 对齐 {entry.filename}")
            file.seek(entry.header_offset)
            local = file.read(30)
            require(local[:4] == b"PK\x03\x04", "ZIP 本地文件头无效")
            pos = entry.header_offset + 30 + sum(struct.unpack_from("<HH", local, 26))
            require(pos % PAGE == 0, f"ZIP 未对齐至 16 KiB {entry.filename}")
            with archive.open(entry) as stream:
                try:
                    alignment = elf_alignment(stream, entry.file_size, abi)
                except ValueError as exc:
                    raise ValueError(f"{entry.filename} · {exc}") from exc
            bits = ABI[abi][0]
            require(alignment >= (PAGE if bits == 64 or strict32 else 4096),
                    f"ELF 对齐不足 {entry.filename}，最小 LOAD 对齐为 {alignment} 字节")
            libraries.append(dict(file=entry.filename, bits=bits, offset=pos, alignment=alignment))
    require(any(lib["file"].startswith("lib/arm64-v8a/") for lib in libraries), "未找到 arm64-v8a 原生库")
    return libraries


def update_fields(item, minimum=0, notes="", url=None):
    """Match RIDGE-Server/internal/rollout/config.go. Preserve unrelated live settings."""
    channel, code = item["channel"], item["code"]
    require(channel in CHANNELS and 1 <= code <= 2100000000 and VERSION.fullmatch(item["name"]),
            "更新版本或渠道无效")
    require(0 <= minimum <= code, "最低建议版本号必须为 0 到当前版本号之间的整数")
    require(len(notes) <= 600 and not INVALID.search(notes), "更新说明超过 600 字或含无效字符")
    preview = f"https://trails.maplezhang.top/releases/ridge-{code}.apk"
    if item.get("package") in (PACKAGE + ".lab", PACKAGE + ".lab.net"):
        require(not url and minimum == 0, "隔离内测包不发布到原预览更新地址")
        url = ""
    if url is None:
        url = {"preview": preview, "play": PLAY_URL, "china": ""}[channel]
    if not url:
        require(minimum == 0, "关闭提醒时最低建议版本号须为 0")
    else:
        require({"preview": url == preview, "play": url == PLAY_URL,
                 "china": bool(GALLERY.fullmatch(url))}[channel], "更新地址不符合所选渠道规则")
    return dict(code=code, name=item["name"], minimum=minimum, url=url, notes=notes)


def format_report(result):
    item = result["apk"]
    update = result["update"]
    old = result["previous"]
    libs = result["libraries"]
    narrow = [lib["file"] for lib in libs if lib["alignment"] < PAGE]
    count64 = sum(lib["bits"] == 64 for lib in libs)
    lines = [
        "RIDGE 本地 APK 校验通过 · " + CHANNELS[item["channel"]],
        f"{item['package']}  {item['name']} ({item['code']})  minSdk {item['minSdk']}  targetSdk {item['targetSdk']}",
        "APK SHA-256  " + item["sha256"],
        "证书 SHA-256  " + item["certificate"],
        f"ZIP 16 KiB 对齐通过，共 {len(libs)} 个原生库。{count64} 个 64 位 ELF 均满足 16 KiB 对齐。",
    ]
    if narrow:
        lines.append(f"注意，以下 {len(narrow)} 个 32 位 ELF 仅满足 4 KiB 对齐。")
        lines.extend("  " + path for path in narrow)
    if old:
        lines.append(f"与 {old['name']} ({old['code']}) 同包名、同渠道、同证书，版本号已递增。")
        if old["legacyChannel"]:
            lines.append("旧包未定义渠道字段，依据 0.7.0 的预览构建类型和已知证书识别。")
    if item["debugCertificate"]:
        lines.append("使用预览签名，禁止投放正式商店。")
    lines.extend(["", "管理台填写建议", "本地交付文件名  " + result["filename"],
                  "渠道  " + CHANNELS[item["channel"]], "版本名  " + update["name"],
                  f"版本号  {update['code']}", f"最低建议版本号  {update['minimum']}",
                  "更新地址  " + (update["url"] or "留空，更新提醒关闭"),
                  "更新说明  " + (update["notes"] or "尚未填写")])
    if item["package"] in (PACKAGE + ".lab", PACKAGE + ".lab.net"):
        lines.append("内测包与正式包相互隔离，不能作为旧版本的覆盖更新。")
    elif item["channel"] == "preview":
        lines.append("如需发布提醒，先核对已上传的同名 APK 文件及其 SHA-256。后台会检查文件存在且非空。")
    elif item["channel"] == "china":
        lines.append("国内版仅支持华为应用市场的真实详情页，未获地址前保持提醒关闭。")
    lines.append("发布前刷新并保留当前公告与功能开关。本工具未上传文件，也未修改线上配置。")
    return "\n".join(lines)


def stage(folder, path, result):
    """Create a new local directory. Never overwrite a previous delivery."""
    folder = folder.absolute()
    require(not folder.exists() and not folder.is_symlink(), "交付目录已存在，请另选新目录")
    folder.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=folder.parent) as temp:
        dest = Path(temp)
        copy = dest / result["filename"]
        shutil.copyfile(path, copy)
        digest = result["apk"]["sha256"]
        require(sha256(copy) == digest, "交付副本 SHA-256 与校验时不一致")
        (dest / "SHA256SUMS").write_text(f"{digest}  {copy.name}\n", encoding="utf-8")
        (dest / "delivery.json").write_text(json.dumps(result, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")
        (dest / "管理台填写说明.txt").write_text(format_report(result)+"\n", encoding="utf-8")
        dest.rename(folder)


def main():
    parser = argparse.ArgumentParser(description="RIDGE 本地 APK 校验，无联网、安装或发布操作")
    parser.add_argument("apk", type=Path)
    parser.add_argument("--channel", choices=CHANNELS, required=True)
    baseline = parser.add_mutually_exclusive_group(required=True)
    baseline.add_argument("--previous", type=Path, help="同一渠道上一轮签名 APK")
    baseline.add_argument("--first", action="store_true", help="该渠道首次发行")
    parser.add_argument("--certificate", help="可信签名证书 SHA-256，正式首发必填")
    parser.add_argument("--previous-sha256", help="可信上一轮 APK SHA-256")
    parser.add_argument("--expected-code", type=int)
    parser.add_argument("--expected-version")
    parser.add_argument("--minimum", type=int, default=0)
    parser.add_argument("--notes", default="")
    parser.add_argument("--url", help="国内版填真实华为详情页，其他渠道默认按后台规则生成")
    parser.add_argument("--strict-32", action="store_true", help="32 位 ELF 也须 16 KiB 对齐")
    parser.add_argument("--stage", type=Path, help="写入全新本地目录，默认仅输出报告")
    parser.add_argument("--json", action="store_true", help="在标准输出生成 JSON")
    parser.add_argument("--sdk", type=Path)
    args = parser.parse_args()
    tools = sdk_tools(args.sdk)
    path = args.apk.resolve()
    item = inspect_apk(path, tools)
    require(args.channel == item["channel"], f"渠道不匹配，实际为 {item['channel']}")
    if args.expected_code is not None:
        require(item["code"] == args.expected_code, "版本号与交付计划不一致")
    if args.expected_version is not None:
        require(item["name"] == args.expected_version, "版本名与交付计划不一致")
    old = inspect_apk(args.previous.resolve(), tools, True) if args.previous else None
    if args.previous_sha256 is not None:
        require(old and old["sha256"] == fingerprint(args.previous_sha256), "上轮 APK 校验和不匹配")
    identity(item, args.channel, old, args.certificate)
    update = update_fields(item, args.minimum, args.notes, args.url)
    run(tools["zipalign"], "-c", "-P", "16", "4", path)
    libs = native_libraries(path, args.strict_32)
    require(sha256(path) == item["sha256"], "原 APK 已改变，请重新校验")
    filename = f"ridge-{item['code']}.apk" if args.channel == "preview" else f"ridge-{args.channel}-{item['code']}.apk"
    result = dict(apk=item, previous=old, libraries=libs, update=update, filename=filename)
    if args.stage:
        stage(args.stage, path, result)
    print(json.dumps(result, ensure_ascii=False, indent=2) if args.json else format_report(result))


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, zipfile.BadZipFile, struct.error, subprocess.SubprocessError) as error:
        print(f"本地校验失败 · {error}", file=sys.stderr)
        sys.exit(1)
