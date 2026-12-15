#!/usr/bin/env python3
"""Compare two synchronized GPX recordings locally. Emit only aggregate differences."""
from __future__ import annotations

import argparse
from bisect import bisect_right
from dataclasses import dataclass
from datetime import datetime, timezone
import json
import math
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

SECOND = 1_000_000
EPOCH = datetime(1970, 1, 1, tzinfo=timezone.utc)
MAX_BYTES = 32 * 1024 * 1024
MAX_POINTS = 200_000
MAX_SAMPLES = 500_000
RADIUS = 6_371_000.0  # Same sphere as Meter.kt / geoDistance.


class InvalidTrack(ValueError):
    """Messages must not echo file contents, coordinates, timestamps or filenames."""


@dataclass(frozen=True, slots=True)
class Point:
    us: int
    lat: float
    lon: float
    ele: float | None


def distance(a: Point, b: Point) -> float:
    x = math.sin(math.radians(b.lat - a.lat) / 2)
    y = math.sin(math.radians(b.lon - a.lon) / 2)
    h = x * x + math.cos(math.radians(a.lat)) * math.cos(math.radians(b.lat)) * y * y
    return 2 * RADIUS * math.asin(math.sqrt(min(1.0, h)))


def timestamp(value: str) -> int:
    pattern = r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:[0-5]\d)"
    if not re.fullmatch(pattern, value) or value.endswith("-00:00"):
        raise InvalidTrack("时间需要包含日期、时刻和明确的时区。")
    try:
        t = datetime.fromisoformat(value.removesuffix("Z") + ("+00:00" if value.endswith("Z") else ""))
        if t.tzinfo is None:
            raise InvalidTrack("时间需要包含 UTC 或时区偏移。")
        delta = t - EPOCH
    except InvalidTrack:
        raise
    except (ValueError, OverflowError):
        raise InvalidTrack("时间格式不正确。") from None
    return (delta.days * 86400 + delta.seconds) * SECOND + delta.microseconds


def number(raw: str | None, low: float, high: float) -> float:
    try:
        result = float(raw or "")
    except ValueError:
        raise InvalidTrack("经纬度或海拔格式不正确。") from None
    if not low <= result <= high:
        raise InvalidTrack("经纬度或海拔超出范围。")
    return result


def parse_gpx(raw: bytes) -> list[list[Point]]:
    if len(raw) > MAX_BYTES:
        raise InvalidTrack("文件超过 32 MiB。")
    if b"\0" in raw or b"<!DOCTYPE" in raw or b"<!ENTITY" in raw:
        raise InvalidTrack("仅接受不含 DTD 的 UTF-8 GPX。")
    try:
        root = ET.fromstring(raw.decode("utf-8-sig"))
    except (UnicodeError, ET.ParseError, ValueError, LookupError):
        raise InvalidTrack("无法解析 GPX，请检查 UTF-8 编码与 XML 格式。") from None
    prefixes = ("", "{http://www.topografix.com/GPX/1/0}", "{http://www.topografix.com/GPX/1/1}")
    ns = next((p for p in prefixes if root.tag == p + "gpx"), None)
    if ns is None:
        raise InvalidTrack("仅支持 GPX 1.0 或 1.1 轨迹。")
    segments = []
    last_us = None
    count = 0
    for segment in root.findall(f"{ns}trk/{ns}trkseg"):
        points = []
        for node in segment.findall(ns + "trkpt"):
            count += 1
            if count > MAX_POINTS:
                raise InvalidTrack("单份轨迹超过 20 万个点。")
            times = node.findall(ns + "time")
            heights = node.findall(ns + "ele")
            if len(times) != 1 or len(heights) > 1:
                raise InvalidTrack(f"第 {count} 点缺少时间或包含重复字段。")
            us = timestamp((times[0].text or "").strip())
            if last_us is not None and us <= last_us:
                raise InvalidTrack(f"第 {count} 点时间重复或倒退。请检查设备时钟和轨迹顺序。")
            last_us = us
            points.append(Point(us, number(node.get("lat"), -90, 90), number(node.get("lon"), -180, 180),
                                number(heights[0].text, -12000, 10000) if heights else None))
        if points:
            segments.append(points)
    if not segments:
        raise InvalidTrack("没有带时间的轨迹点，请导出实骑记录的 GPX。")
    return segments


def load(path: Path, role: str) -> list[list[Point]]:
    try:
        with path.open("rb") as file:
            return parse_gpx(file.read(MAX_BYTES + 1))
    except InvalidTrack as exc:
        raise InvalidTrack(f"{role}文件异常。{exc}") from None
    except (OSError, ValueError):
        raise InvalidTrack(f"{role}文件无法读取。") from None


class Run:
    """A single continuous time interval, with no pauses or long gaps."""

    def __init__(self, points: list[Point]):
        self.points = points
        self.times = [p.us for p in points]
        self.start, self.end = self.times[0], self.times[-1]
        self.metres = [0.0]
        self.peak = 0.0
        for a, b in zip(points, points[1:]):
            d = distance(a, b)
            self.metres.append(self.metres[-1] + d)
            self.peak = max(self.peak, d * 3.6 * SECOND / (b.us - a.us))

    def index(self, us: int) -> tuple[int, float]:
        if not self.start <= us <= self.end:
            raise InvalidTrack("请求的时刻超出连续轨迹。")
        i = bisect_right(self.times, us) - 1
        if self.times[i] == us:
            return i, 0.0
        return i, (us - self.times[i]) / (self.times[i + 1] - self.times[i])

    def at(self, us: int) -> tuple[Point, float]:
        i, t = self.index(us)
        a = self.points[i]
        if not t:
            return a, 0.0
        b = self.points[i + 1]
        # Linear local interpolation with a wrapped longitude for short GPS steps.
        lon_step = (b.lon - a.lon + 180) % 360 - 180
        height = None if a.ele is None or b.ele is None else a.ele + t * (b.ele - a.ele)
        point = Point(us, a.lat + t * (b.lat - a.lat), (a.lon + t * lon_step + 180) % 360 - 180, height)
        return point, min(us - a.us, b.us - us) / SECOND

    def along(self, us: int) -> float:
        i, t = self.index(us)
        if not t:
            return self.metres[i]
        return self.metres[i] + t * (self.metres[i + 1] - self.metres[i])


class Track:
    def __init__(self, segments: list[list[Point]], gap_us: int):
        self.first, self.last = segments[0][0], segments[-1][-1]
        self.runs: list[Run] = []
        gaps = 0
        longest_gap = 0
        for points in segments:
            start = 0
            for i in range(1, len(points)):
                dt = points[i].us - points[i - 1].us
                if dt > gap_us:
                    gaps += 1
                    longest_gap = max(dt, longest_gap)
                    self.runs.append(Run(points[start:i]))
                    start = i
            self.runs.append(Run(points[start:]))
        self.support_us = sum(r.end - r.start for r in self.runs)
        self.summary = {
            "points": sum(map(len, segments)),
            "segments": len(segments),
            "long_gaps": gaps,
            "longest_gap_s": longest_gap / SECOND,
            "isolated_points": sum(r.start == r.end for r in self.runs),
            "elapsed_s": (self.last.us - self.first.us) / SECOND,
            "supported_s": self.support_us / SECOND,
            "supported_m": sum(r.metres[-1] for r in self.runs),
            "max_step_kmh": max(r.peak for r in self.runs) if self.support_us else None,
        }

    def after(self, us: int) -> float:
        return sum(r.metres[-1] - r.along(max(us, r.start)) for r in self.runs if r.end > us)


def intersections(a: Track, b: Track):
    i = j = 0
    while i < len(a.runs) and j < len(b.runs):
        left, right = a.runs[i], b.runs[j]
        start, end = max(left.start, right.start), min(left.end, right.end)
        if start < end:
            yield left, right, start, end
        if left.end <= right.end:
            i += 1
        if right.end <= left.end:
            j += 1


def errors(values: list[float]) -> dict | None:
    if not values:
        return None
    absolute = sorted(map(abs, values))
    n = len(values)
    return {"n": n, "mean_signed": math.fsum(values) / n, "mean_abs": math.fsum(absolute) / n,
            "p50_abs": absolute[(n - 1) // 2], "p95_abs": absolute[math.ceil(n * .95) - 1],
            "max_abs": absolute[-1]}


def pct(n: float, d: float) -> float | None:
    return 100 * n / d if d else None


def compare(ridge: list[list[Point]], reference: list[list[Point]], gap_s: float = 5,
            window_s: int = 5) -> dict:
    """Use absolute timestamps, apply no clock fitting or spatial outlier removal."""
    if not .1 <= gap_s <= 60 or not 1 <= window_s <= 60:
        raise InvalidTrack("断点阈值须为 0.1 至 60 秒，速度窗口须为 1 至 60 秒。")
    a, b = Track(ridge, round(gap_s * SECOND)), Track(reference, round(gap_s * SECOND))
    span_us = max(0, min(a.last.us, b.last.us) - max(a.first.us, b.first.us))
    common_us = blocks = 0
    a_m = b_m = 0.0
    xy, z, dt_a, dt_b, speed = [], [], [], [], []
    last_error = peak_a = peak_b = None
    step = window_s * SECOND
    for aa, bb, start, end in intersections(a, b):
        blocks += 1
        common_us += end - start
        a_m += aa.along(end) - aa.along(start)
        b_m += bb.along(end) - bb.along(start)
        # One-second ticks anchored to this overlap, plus its exact end once.
        count = (end - start - 1) // SECOND + 1
        if len(xy) + count + 1 > MAX_SAMPLES:
            raise InvalidTrack("共同采样点超过 50 万，请按次对比。")
        for index in range(count + 1):
            us = min(end, start + index * SECOND)
            p, t1 = aa.at(us)
            q, t2 = bb.at(us)
            xy.append(distance(p, q))
            dt_a.append(t1)
            dt_b.append(t2)
            if p.ele is not None and q.ele is not None:
                z.append(p.ele - q.ele)
        last_error = xy[-1]
        # Compare distances along each original polyline, not endpoint chords.
        for us in range(start, end - step + 1, step):
            va = (aa.along(us + step) - aa.along(us)) * 3.6 / window_s
            vb = (bb.along(us + step) - bb.along(us)) * 3.6 / window_s
            speed.append(va - vb)
            peak_a = max(peak_a or 0, va)
            peak_b = max(peak_b or 0, vb)

    warnings = []
    if not common_us:
        warnings.append("没有共同连续时段，不能评价同步定位误差。请核对时钟、分段和采样间隔。")
    elif common_us < max(a.support_us, b.support_us, span_us):
        warnings.append("仅部分时间可比，请结合双方覆盖率和未覆盖的尾程解读。")
    if not speed:
        warnings.append("共同连续时段不足一个完整速度窗口。")
    if len(z) < len(xy):
        warnings.append("部分时刻缺少海拔，只比较双方均有海拔的点。")
    if a.last.us != b.last.us:
        warnings.append("双方末点时间不同，末点距离包含骑行时间差。")
    return {
        "schema": 1,
        "comparable": bool(common_us),
        "gap_s": gap_s, "speed_window_s": window_s,
        "ridge": a.summary, "reference": b.summary,
        "overlap": {"blocks": blocks, "seconds": common_us / SECOND, "wall_intersection_s": span_us / SECOND,
                    "ridge_pct": pct(common_us, a.support_us), "reference_pct": pct(common_us, b.support_us),
                    "wall_pct": pct(common_us, span_us)},
        "clock": {"first_delta_s": (a.first.us - b.first.us) / SECOND,
                  "last_delta_s": (a.last.us - b.last.us) / SECOND,
                  "elapsed_delta_s": a.summary["elapsed_s"] - b.summary["elapsed_s"],
                  "ridge_nearest_sample_s": errors(dt_a), "reference_nearest_sample_s": errors(dt_b)},
        "distance": {"ridge_common_m": a_m if common_us else None, "reference_common_m": b_m if common_us else None,
                     "delta_m": a_m - b_m if common_us else None, "delta_pct": pct(a_m - b_m, b_m)},
        "position_m": errors(xy),
        "finish": {"last_points_m": distance(a.last, b.last), "last_common_m": last_error,
                   "reference_after_ridge_m": b.after(a.last.us), "ridge_after_reference_m": a.after(b.last.us)},
        "speed_kmh": {"delta": errors(speed), "ridge_window_peak": peak_a, "reference_window_peak": peak_b},
        "elevation_delta_m": errors(z),
        "warnings": warnings,
        "limits": [
            "差值方向为 RIDGE 减参考设备。参考轨迹也会存在定位误差，结果仅代表两份记录之间的差异。",
            "首末时间差包含启动和停止差异。最近样本的时间差反映插值跨度，无法单独推断设备时钟偏差。",
            "水平距离按球面计算。速度来自 GPX 位移，不能复原应用内滤波后的瞬时速度、峰值或移动用时。",
            "海拔可能采用不同高程基准或经过气压校正。未根据高度差推断真实累计爬升。",
        ],
    }


def fmt(value, unit="", signed=False):
    if value is not None and abs(value) < .005:
        value = 0.0
    return "—" if value is None else (f"{value:+.2f}" if signed else f"{value:.2f}") + unit


def summary(r: dict) -> str:
    a, b = r["ridge"], r["reference"]
    overlap, clock, d = r["overlap"], r["clock"], r["distance"]
    xy, end, vel, z = r["position_m"], r["finish"], r["speed_kmh"], r["elevation_delta_m"]
    lines = [
        "RIDGE 实骑对照   ·   差值按 RIDGE 减参考设备计算",
        f"断点阈值 {r['gap_s']:g} 秒    速度窗口 {r['speed_window_s']} 秒",
    ]
    for name, data in (("RIDGE", a), ("参考设备", b)):
        lines.append(f"{name}   {data['points']} 点   {data['segments']} 段   {data['long_gaps']} 处长间隔"
                     f"   连续记录 {fmt(data['supported_s'], ' 秒')}   {fmt(data['supported_m'], ' m')}"
                     f"   单步峰值 {fmt(data['max_step_kmh'], ' km/h')}")
    lines += [
        f"共同比较 {overlap['blocks']} 段   {fmt(overlap['seconds'], ' 秒')}"
        f"   RIDGE 覆盖 {fmt(overlap['ridge_pct'], '%')}   参考覆盖 {fmt(overlap['reference_pct'], '%')}"
        f"   交集时长覆盖 {fmt(overlap['wall_pct'], '%')}",
        f"首点时间差 {fmt(clock['first_delta_s'], ' 秒', True)}"
        f"   末点时间差 {fmt(clock['last_delta_s'], ' 秒', True)}"
        f"   总时长差 {fmt(clock['elapsed_delta_s'], ' 秒', True)}",
        f"共同里程   RIDGE {fmt(d['ridge_common_m'], ' m')}   参考 {fmt(d['reference_common_m'], ' m')}"
        f"   差 {fmt(d['delta_m'], ' m', True)}   {fmt(d['delta_pct'], '%', True)}",
        f"最后共同时刻相距 {fmt(end['last_common_m'], ' m')}   各自末点相距 {fmt(end['last_points_m'], ' m')}",
        f"RIDGE 结束后参考轨迹仍有 {fmt(end['reference_after_ridge_m'], ' m')}"
        f"   参考结束后 RIDGE 仍有 {fmt(end['ridge_after_reference_m'], ' m')}",
        f"窗口速度峰值   RIDGE {fmt(vel['ridge_window_peak'], ' km/h')}"
        f"   参考 {fmt(vel['reference_window_peak'], ' km/h')}",
    ]
    for label, stats, unit, signed in (
        ("同步水平距离", xy, " m", False), ("速度差", vel["delta"], " km/h", True),
        ("海拔差", z, " m", True), ("RIDGE 最近样本间隔", clock["ridge_nearest_sample_s"], " 秒", False),
        ("参考最近样本间隔", clock["reference_nearest_sample_s"], " 秒", False),
    ):
        if stats is None:
            lines.append(f"{label}   —")
            continue
        bias = f"   平均差 {fmt(stats['mean_signed'], unit, True)}" if signed else ""
        lines.append(f"{label}   {stats['n']} 组{bias}   绝对值均值 {fmt(stats['mean_abs'], unit)}"
                     f"   P50 {fmt(stats['p50_abs'], unit)}   P95 {fmt(stats['p95_abs'], unit)}"
                     f"   最大 {fmt(stats['max_abs'], unit)}")
    return "\n".join(lines + [""] + r["warnings"] + r["limits"])


class PrivateParser(argparse.ArgumentParser):
    def error(self, message):
        self.exit(2, "参数不正确。运行 compare.py --help 查看用法。\n")


def main(argv=None) -> int:
    parser = PrivateParser(prog="compare.py", description="离线对照同时记录的两份 GPX。输出仅含汇总数据。")
    parser.add_argument("ridge", type=Path, help="RIDGE 实骑 GPX")
    parser.add_argument("reference", type=Path, help="同步参考设备 GPX")
    parser.add_argument("--gap-s", type=float, default=5, help="超过此秒数则断开，默认 5 秒")
    parser.add_argument("--window-s", type=int, default=5, help="连续测速窗口的整秒数，默认 5 秒")
    parser.add_argument("--json", action="store_true", help="输出 JSON 供批量对照")
    args = parser.parse_args(argv)
    try:
        result = compare(load(args.ridge, "RIDGE"), load(args.reference, "参考"), args.gap_s, args.window_s)
    except InvalidTrack as e:
        print(str(e), file=sys.stderr)
        return 2
    print(json.dumps(result, ensure_ascii=False, allow_nan=False, indent=2) if args.json else summary(result))
    return 0 if result["comparable"] else 3


if __name__ == "__main__":
    sys.exit(main())
