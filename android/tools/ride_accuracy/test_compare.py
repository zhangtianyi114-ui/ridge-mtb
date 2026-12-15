"""Synthetic data only. No private track files, location services or network."""
import contextlib
from datetime import datetime, timedelta, timezone
from io import StringIO
import json
import math
from pathlib import Path
import tempfile
import unittest

import compare as c


def pt(t, x=None, altitude=120, y=0):
    x = 5 * t if x is None else x
    return c.Point(round(t * c.SECOND), math.degrees(y / c.RADIUS), math.degrees(x / c.RADIUS), altitude)


def series(times, **kwargs):
    return [pt(t, **kwargs) for t in times]


def gpx(segments, zone=0, ns=' xmlns="http://www.topografix.com/GPX/1/1"'):
    epoch = datetime(2026, 12, 15, 12, 0, 0, tzinfo=timezone.utc)
    parts = ['<?xml version="1.0" encoding="UTF-8"?>', '<gpx version="1.1" creator="RIDGE"' + ns + '>',
             '<trk><name>个人名字PRIVATE_NAME</name>']
    for seg in segments:
        parts.append('<trkseg>')
        for p in seg:
            t = (epoch + timedelta(microseconds=p.us)).astimezone(timezone(timedelta(hours=zone)))
            stamp = t.isoformat(timespec="milliseconds").replace("+00:00", "Z")
            parts.append(f'<trkpt lat="{p.lat:.7f}" lon="{p.lon:.7f}">')
            if p.ele is not None:
                parts.append(f'<ele>{p.ele:.2f}</ele>')
            parts.append(f'<time>{stamp}</time></trkpt>')
        parts.append('</trkseg>')
    parts.append('</trk></gpx>')
    return ''.join(parts).encode()


class AccuracyTest(unittest.TestCase):
    def test_known_offset_different_sample_rates(self):
        a = [series(range(11), y=8, altitude=123.5)]
        b = [series(range(0, 11, 2))]
        result = c.compare(a, b)
        self.assertEqual(result["overlap"]["seconds"], 10)
        self.assertEqual(result["position_m"]["n"], 11)
        self.assertAlmostEqual(result["position_m"]["p95_abs"], 8, places=5)
        self.assertAlmostEqual(result["elevation_delta_m"]["mean_signed"], 3.5)
        self.assertAlmostEqual(result["speed_kmh"]["ridge_window_peak"], 18)
        self.assertAlmostEqual(result["speed_kmh"]["delta"]["max_abs"], 0)
        self.assertEqual(result["clock"]["reference_nearest_sample_s"]["max_abs"], 1)
        self.assertEqual(result["clock"]["ridge_nearest_sample_s"]["max_abs"], 0)

    def test_no_implicit_clock_correction(self):
        a = [[pt(t + 2, x=t * 5) for t in range(11)]]
        b = [series(range(11))]
        result = c.compare(a, b)
        self.assertEqual(result["clock"]["first_delta_s"], 2)
        self.assertEqual(result["clock"]["last_delta_s"], 2)
        self.assertEqual(result["overlap"]["reference_pct"], 80)
        self.assertAlmostEqual(result["finish"]["last_common_m"], 10)
        self.assertAlmostEqual(result["finish"]["last_points_m"], 0)

    def test_shorter_ridge_finds_missing_tail_and_signs(self):
        result = c.compare([series(range(9))], [series(range(11))])
        self.assertEqual(result["clock"]["elapsed_delta_s"], -2)
        self.assertAlmostEqual(result["finish"]["last_common_m"], 0)
        self.assertAlmostEqual(result["finish"]["last_points_m"], 10)
        self.assertAlmostEqual(result["finish"]["reference_after_ridge_m"], 10)
        self.assertEqual(result["finish"]["ridge_after_reference_m"], 0)
        self.assertAlmostEqual(result["distance"]["reference_common_m"], 40)
        self.assertAlmostEqual(result["distance"]["delta_m"], 0)

    def test_breaks_not_bridged_even_when_short(self):
        a = [series([0, 1, 2]), series([3, 4, 5])]
        b = [series(range(6))]
        result = c.compare(a, b)
        self.assertEqual(result["ridge"]["segments"], 2)
        self.assertEqual(result["overlap"]["blocks"], 2)
        self.assertEqual(result["overlap"]["wall_pct"], 80)
        self.assertEqual(result["overlap"]["ridge_pct"], 100)
        self.assertAlmostEqual(result["distance"]["ridge_common_m"], 20)
        self.assertAlmostEqual(result["distance"]["reference_common_m"], 20)
        self.assertIsNone(result["speed_kmh"]["delta"])

    def test_partial_overlap_and_long_holes(self):
        a = [series([0, 1, 8, 9, 10])]
        b = [series([.5, 1.5, 2.5, 3.5]), series([7, 8, 9.25])]
        result = c.compare(a, b)
        self.assertEqual(result["ridge"]["long_gaps"], 1)
        self.assertEqual(result["ridge"]["longest_gap_s"], 7)
        self.assertEqual(result["overlap"]["seconds"], 1.75)
        self.assertEqual(result["position_m"]["n"], 5)
        self.assertAlmostEqual(result["distance"]["ridge_common_m"], 8.75)
        self.assertAlmostEqual(result["finish"]["ridge_after_reference_m"], 3.75)
        self.assertEqual(c.compare(a, b, gap_s=7)["ridge"]["long_gaps"], 0)

    def test_no_overlap_and_isolated_points_do_not_score_zero(self):
        for a in ([series([0, 1])], [series([2]), series([3])]):
            result = c.compare(a, [series([1, 2, 3])])
            self.assertFalse(result["comparable"])
            self.assertIsNone(result["distance"]["delta_m"])
            self.assertIsNone(result["finish"]["last_common_m"])
            self.assertIsNone(result["position_m"])
        self.assertIsNone(result["overlap"]["ridge_pct"])
        self.assertIsNone(result["ridge"]["max_step_kmh"])

    def test_missing_heights_are_not_filled(self):
        a = [[pt(0, altitude=80), pt(2, altitude=None), pt(4, altitude=85)]]
        result = c.compare(a, [series(range(5))])
        self.assertEqual(result["elevation_delta_m"]["n"], 2)
        self.assertEqual(result["elevation_delta_m"]["mean_signed"], -37.5)
        b = c.compare(a, [series(range(5), altitude=None)])
        self.assertIsNone(b["elevation_delta_m"])

    def test_window_speed_uses_path_not_chord_and_keeps_spikes(self):
        a = [[pt(0, 0), pt(1, 15), pt(2, 0), pt(3, 0), pt(4, 0), pt(5, 0)]]
        result = c.compare(a, [series(range(6), x=0)])
        self.assertAlmostEqual(result["ridge"]["max_step_kmh"], 54)
        self.assertAlmostEqual(result["speed_kmh"]["delta"]["mean_signed"], 21.6)
        self.assertIsNone(result["distance"]["delta_pct"])
        self.assertAlmostEqual(result["position_m"]["max_abs"], 15)

    def test_date_line_uses_short_arc(self):
        run = c.Run([c.Point(0, 0, 179.9999, 0), c.Point(2 * c.SECOND, 0, -179.9999, 0)])
        self.assertAlmostEqual(abs(run.at(c.SECOND)[0].lon), 180)
        self.assertLess(run.metres[-1], 23)
        with self.assertRaises(c.InvalidTrack):
            run.at(-1)

    def test_ridge_export_and_reference_timezone_agree(self):
        sample = [[pt(0), pt(1.034)], [pt(4), pt(5, altitude=None)]]
        a = c.parse_gpx(gpx(sample))
        for ns in ('', ' xmlns="http://www.topografix.com/GPX/1/0"'):
            b = c.parse_gpx(gpx(sample, zone=8, ns=ns))
            self.assertEqual(a, b)
            self.assertEqual(c.compare(a, b)["overlap"]["seconds"], 2.034)
        self.assertIsNone(a[-1][-1].ele)

    def test_invalid_samples_fail_instead_of_reordering(self):
        good = gpx([series([0, 1])])
        invalid = [
            gpx([series([1, 0])]), gpx([series([1]), series([1])]),
            good.replace(b'lat="0.0000000"', b'lat="90.2"'),
            good.replace(b"120.00", b"NaN"),
            good.replace(b".000Z", b".000"),
            good.replace(b"<time>", b"<time/><time>"),
            good.replace(b"time>", b"other>"),
            b"<!DOCTYPE gpx><gpx />", b"<gpx><rte/></gpx>", b"<not-gpx/>",
            good[:-7], b"\xff",
        ]
        for i, raw in enumerate(invalid):
            with self.subTest(i=i), self.assertRaises(c.InvalidTrack):
                c.parse_gpx(raw)
        for gap in (0, -1, math.nan, 61):
            with self.assertRaises(c.InvalidTrack):
                c.compare([series([0, 1])], [series([0, 1])], gap_s=gap)

    def test_cli_private_reports_and_exit_codes(self):
        sample = gpx([[c.Point(0, 30.1234567, 119.7654321, 99), c.Point(c.SECOND, 30.1234568, 119.7654321, 98)]])
        with tempfile.TemporaryDirectory() as d:
            ridge = Path(d, "PRIVATE_RIDER.gpx")
            reference = Path(d, "PRIVATE_BIKE.gpx")
            ridge.write_bytes(sample)
            for content, options, code in ((sample, [], 0), (sample, ["--json"], 0),
                                           (gpx([series([3, 4])]), ["--json"], 3),
                                           (sample.replace(b"99.00", b"PRIVATE_NAME"), [], 2),
                                           (None, [], 2)):
                if content is None:
                    reference.unlink()
                else:
                    reference.write_bytes(content)
                out = StringIO()
                with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
                    self.assertEqual(c.main([str(ridge), str(reference), *options]), code)
                report = out.getvalue()
                if "--json" in options:
                    self.assertEqual(json.loads(report)["comparable"], code == 0)
                for private in ("PRIVATE", "30.1234567", "119.7654321", "2026-12", "12:00:", d):
                    self.assertNotIn(private, report)


if __name__ == "__main__":
    unittest.main()
