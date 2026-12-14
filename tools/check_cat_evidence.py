import argparse
import csv
import json
import math
from pathlib import Path
import statistics
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parent.parent
TEST_FOLDERS = (
    "core/domain/build/test-results/test",
    "core/data/build/test-results/testDebugUnitTest",
    "feature/settings/build/test-results/testDebugUnitTest",
    "feature/radar/build/test-results/testDebugUnitTest",
    "feature/ft4/build/test-results/testDebugUnitTest",
    "feature/jtty/build/test-results/testDebugUnitTest",
)
MODEL_TESTS = {
    "Yaesu FT-817/818": ("Ft817NativeSplitTest",),
    "Yaesu FT-857/897": ("CatSerialLoopbackTest",),
    "Yaesu FTX-1": ("Ftx1ControllerTest", "Ftx1BluetoothConnectionTest"),
    "Yaesu FT-991/991A": ("Ftx1ControllerTest",),
    "Icom IC-705": (
        "Ic705ControllerTest",
        "Ic705BluetoothConnectionTest",
        "IcomLanSessionTest",
    ),
    "Icom IC-820": ("Ic705ControllerTest", "CatSerialLoopbackTest"),
    "Icom IC-910/D/H": ("SatelliteControlRegressionTest", "CatSerialLoopbackTest"),
    "Icom IC-9700": ("SatelliteControlRegressionTest", "CatSerialLoopbackTest"),
    "Icom IC-9100": ("SatelliteControlRegressionTest",),
    "Vero VR-N76": ("N76ControllerTest", "N76LoopbackTest", "N76AudioTest"),
    "Quansheng UV-K1 (L4S)": ("L4sControllerTest", "L4sSimulatorTest"),
    "Quansheng UV-K5 V3 (L4S)": ("L4sControllerTest", "L4sSimulatorTest"),
    "SDR (rigctld)": ("HamlibRigctldControllerTest",),
}
NAMED_CASES = {
    "Icom IC-821H": "ic821PresetUsesMainTxSubRxWithoutClaimingHardwareSatActivation",
    "Yaesu FT-847": "ft847AddressesBothSatelliteVfosAndChecksKeyingReadback",
    "FlexRadio SmartSDR": "smartSdrUsesLiveSliceRolesAndRejectsTuneWithoutStatusReadback",
}
NAMED_CASES.update(
    {
        f"Kenwood {model}": case
        for model, case in (
            ("TH-D74", "thD74"),
            ("TH-D75", "thD75"),
            ("TS-2000", "ts2000"),
            ("TS-790A/E", "ts790"),
            ("TS-990S", "ts990"),
            ("TS-890S", "ts890"),
            ("TS-590S", "ts590"),
            ("TS-590SG", "ts590sg"),
        )
    }
)
NAMED_CASES.update(
    {
        f"Icom {model}": "catalogSingleLegModelsUseTheirOwnAddressAndVerifiedMode"
        for model in (
            "IC-7300",
            "IC-905",
            "IC-7100",
            "IC-706",
            "IC-706MKII",
            "IC-706MKIIG",
        )
    }
)


def collect(root):
    suites = {}
    seen = set()
    summary = dict(tests=0, failures=0, errors=0, skipped=0)
    for folder in TEST_FOLDERS:
        for path in sorted((root / folder).glob("TEST*.xml")):
            suite = ET.parse(path).getroot()
            identity = (folder, suite.get("name"))
            if identity in seen:
                raise ValueError(f"Duplicate test suite: {identity}")
            seen.add(identity)
            for key in summary:
                summary[key] += int(suite.get(key, 0))
            suites[suite.get("name").rsplit(".", 1)[-1]] = {
                "file": path.relative_to(root).as_posix(),
                "cases": {
                    case.get("name"): not any(
                        case.find(tag) is not None
                        for tag in ("failure", "error", "skipped")
                    )
                    for case in suite.findall("testcase")
                },
            }
    return suites, summary


def driver_limits(row):
    """Static driver boundaries, independent of whether a simulator exercised a route."""
    model = row["model"]
    if row["transport"] == "VOX":
        return dict(mode="no_cat", txCtcss="no_cat", layoutControl="no_cat")
    receiver = row.get("layout") == "DUAL_RX"
    if row.get("protocol") == "HAMLIB_RIGCTLD":
        return dict(
            mode="backend_if_writable" if receiver else "backend",
            txCtcss="not_tx" if receiver else "backend",
            layoutControl="backend",
        )
    tone = "driver"
    if model.startswith(("Kenwood ", "FlexRadio ", "Icom IC-706")) or model in {
        "Icom IC-820",
        "Icom IC-821H",
    }:
        tone = "unsupported"
    elif model.startswith("Icom "):
        tone = "ack_only"
    layout = "standalone"
    if row.get("layout") in {"SINGLE", "PRESET"}:
        layout = "driver"
        if row["layout"] == "PRESET" or model in {"Icom IC-821H", "Kenwood TS-790A/E"}:
            layout = "panel_preset"
        elif model == "FlexRadio SmartSDR":
            layout = "existing_slices"
    return dict(
        mode="driver_if_writable" if receiver else "driver",
        txCtcss="not_tx" if receiver else tone,
        layoutControl=layout,
    )


def catalog_evidence(root, suites):
    matrix = root / "core/domain/build/reports/cat/routes.csv"
    with matrix.open(encoding="utf-8", newline="") as stream:
        rows = list(csv.DictReader(stream))
    if not rows or len(rows) != len({tuple(row.items()) for row in rows}):
        raise ValueError("Missing or duplicate route rows")
    for row in rows:
        row["driverLimits"] = driver_limits(row)
    models = []
    for model in dict.fromkeys(row["model"] for row in rows):
        references = []
        for name in MODEL_TESTS.get(model, ()):
            if name in suites:
                references.append(suites[name])
        case = NAMED_CASES.get(model)
        if case:
            references.extend(
                dict(file=suite["file"], cases={case: suite["cases"][case]})
                for suite in suites.values()
                if case in suite["cases"]
            )
        if model == "Kenwood TS-2000" and "SatelliteControlRegressionTest" in suites:
            suite = suites["SatelliteControlRegressionTest"]
            references.append(
                dict(
                    file=suite["file"],
                    cases={
                        name: passed
                        for name, passed in suite["cases"].items()
                        if name.startswith("ts2000")
                    },
                )
            )
        covered = any(any(ref["cases"].values()) for ref in references)
        models.append(
            dict(
                model=model,
                routes=[row for row in rows if row["model"] == model],
                softwareEvidence=references,
                modelSpecificSimulation="partial" if covered else "not_recorded",
                physicalTransport="unmeasured",
                rfAndAudioSettling="unmeasured",
            )
        )
    return models


def read_timing(root):
    timing = root / "core/data/build/reports/cat/stop-timing.csv"
    with timing.open(encoding="utf-8", newline="") as stream:
        trace = list(csv.DictReader(stream))
    samples = {
        (kind, str(delay))
        for kind in ("shared", "independent")
        for delay in (5, 25, 80, 150, 350)
    }
    if (
        len(trace) != len(samples)
        or {(row.get("ptt"), row.get("replyDelayMs")) for row in trace} != samples
        or any(
            row.get("clock") != "virtual_ms" or row.get("rfStop") != "unmeasured"
            for row in trace
        )
    ):
        raise ValueError("Missing simulated stop timing or invalid hardware claim")
    for row in trace:
        requested, command, reply = (
            int(row[key]) for key in ("stopRequested", "offCommand", "offReply")
        )
        if not 0 <= requested <= command <= reply:
            raise ValueError("Invalid stop timing order")
    return trace


def latency(trace, start, end):
    simulated_latency = {}
    for kind in ("shared", "independent"):
        delays = sorted(
            int(row[end]) - int(row[start]) for row in trace if row.get("ptt") == kind
        )
        if delays:
            simulated_latency[kind] = dict(
                clock="virtual_ms",
                samples=len(delays),
                median=statistics.median(delays),
                p95=delays[math.ceil(len(delays) * 0.95) - 1],
                maximum=max(delays),
            )
    return simulated_latency


def report(root):
    suites, summary = collect(root)
    if not summary["tests"]:
        raise ValueError("No JUnit evidence")
    if summary["failures"] or summary["errors"]:
        raise ValueError(f"JUnit failures remain: {summary}")
    models = catalog_evidence(root, suites)
    trace = read_timing(root)
    return dict(
        scope="Software evidence only. A suite reference does not verify every route or operation.",
        suiteSummary=summary,
        models=models,
        stopTiming=trace,
        simulatedStopLatency=latency(trace, "stopRequested", "offReply"),
        simulatedTuningLatency=latency(trace, "write", "restored"),
        hardware="Deferred by user. No radio, USB hardware, RF or audio settling measurements.",
    )


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--output", type=Path, default=ROOT / "build/cat-evidence.json")
    args = parser.parse_args()
    evidence = report(args.root)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(json.dumps(evidence["suiteSummary"]))
    print(
        f"{len(evidence['models'])} model groups, {sum(len(model['routes']) for model in evidence['models'])} catalog routes"
    )


if __name__ == "__main__":
    main()
