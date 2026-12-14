import csv
from pathlib import Path
import tempfile
import unittest

from check_cat_evidence import driver_limits, report


class CatEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.routes = self.root / "core/domain/build/reports/cat/routes.csv"
        self.routes.parent.mkdir(parents=True)
        self.routes.write_text(
            "model,transport,hardware\nKenwood TH-D74,USB,pending\nIcom IC-705,USB,pending\n",
            encoding="utf-8",
        )
        self.junit = (
            self.root
            / "core/data/build/test-results/testDebugUnitTest/TEST-Ic705ControllerTest.xml"
        )
        self.junit.parent.mkdir(parents=True)
        self.junit.write_text(
            '<testsuite name="package.Ic705ControllerTest" tests="2" failures="0" errors="0" skipped="1">'
            '<testcase name="good"/><testcase name="missing"><skipped/></testcase></testsuite>',
            encoding="utf-8",
        )
        timing = self.root / "core/data/build/reports/cat/stop-timing.csv"
        timing.parent.mkdir(parents=True)
        with timing.open("w", encoding="utf-8", newline="") as stream:
            writer = csv.writer(stream)
            writer.writerow(
                (
                    "clock",
                    "rfStop",
                    "ptt",
                    "replyDelayMs",
                    "stopRequested",
                    "offCommand",
                    "offReply",
                    "write",
                    "restored",
                )
            )
            for kind in ("shared", "independent"):
                for delay in (5, 25, 80, 150, 350):
                    writer.writerow(
                        (
                            "virtual_ms",
                            "unmeasured",
                            kind,
                            delay,
                            5,
                            5,
                            12,
                            0,
                            delay + 17,
                        )
                    )

    def test_duplicate_suite_cannot_inflate_count(self):
        self.junit.with_name("TEST-duplicate.xml").write_bytes(self.junit.read_bytes())
        with self.assertRaisesRegex(ValueError, "Duplicate test suite"):
            report(self.root)

    def test_external_backend_and_receiver_do_not_inherit_native_tx_capabilities(self):
        row = dict(model="Icom IC-821H", transport="USB", layout="SINGLE")
        self.assertEqual("panel_preset", driver_limits(row)["layoutControl"])
        self.assertEqual("unsupported", driver_limits(row)["txCtcss"])
        row.update(transport="TCP", protocol="HAMLIB_RIGCTLD", layout="DUAL_RX")
        self.assertEqual("backend_if_writable", driver_limits(row)["mode"])
        self.assertEqual("not_tx", driver_limits(row)["txCtcss"])
        row.update(transport="VOX")
        self.assertEqual("no_cat", driver_limits(row)["mode"])

    def test_repeated_timing_does_not_cover_missing_route(self):
        timing = self.root / "core/data/build/reports/cat/stop-timing.csv"
        timing.write_text(
            timing.read_text().replace("independent", "shared"), encoding="utf-8"
        )
        with self.assertRaisesRegex(ValueError, "stop timing"):
            report(self.root)

    def test_missing_model_coverage_and_skips_stay_explicit(self):
        result = report(self.root)
        self.assertEqual(1, result["suiteSummary"]["skipped"])
        self.assertEqual(7, result["simulatedStopLatency"]["shared"]["p95"])
        self.assertEqual(97, result["simulatedTuningLatency"]["independent"]["median"])
        self.assertEqual("not_recorded", result["models"][0]["modelSpecificSimulation"])
        self.assertEqual("partial", result["models"][1]["modelSpecificSimulation"])
        self.assertFalse(result["models"][1]["softwareEvidence"][0]["cases"]["missing"])
        self.assertEqual("unmeasured", result["models"][1]["physicalTransport"])

    def test_failed_suite_cannot_produce_success_report(self):
        self.junit.write_text(
            '<testsuite name="package.Ic705ControllerTest" tests="1" failures="1"/>',
            encoding="utf-8",
        )
        with self.assertRaisesRegex(ValueError, "JUnit failures"):
            report(self.root)

    def test_duplicate_routes_are_rejected(self):
        with self.routes.open("a", encoding="utf-8") as stream:
            stream.write("Icom IC-705,USB,pending\n")
        with self.assertRaisesRegex(ValueError, "duplicate"):
            report(self.root)

    def test_missing_timing_cannot_masquerade_as_measured(self):
        timing = self.root / "core/data/build/reports/cat/stop-timing.csv"
        timing.write_text("clock,rfStop\nvirtual_ms,measured\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "stop timing"):
            report(self.root)


if __name__ == "__main__":
    unittest.main()
