#!/usr/bin/env python3
"""Fails when the app's unit-test line coverage drops below its floors. Run from android/ after
    ./gradlew createFossDebugUnitTestCoverageReport

Floors cover the packages unit tests are meant for: the transcript reducer and repositories, the
RPC engine, sign-in and the bridge client. Screens are checked by the screenshot tests, which
JaCoCo doesn't count, so they have no floor here. Raise a floor when coverage rises; lower one
only with a reason in the commit.
"""
import sys
import xml.etree.ElementTree as ET

REPORT = "app/build/reports/coverage/test/foss/debug/report.xml"
ROOT = "io/github/rashkash103/hermes"
FLOORS = {
    "data": 80,
    "core/rpc": 85,
    "core/auth": 80,
    "core/bridge": 60,
}


def line_coverage(element):
    for counter in element.findall("counter"):
        if counter.get("type") == "LINE":
            missed, covered = int(counter.get("missed")), int(counter.get("covered"))
            return 100 * covered / (missed + covered) if missed + covered else 0.0
    return 0.0


def main(path):
    packages = {p.get("name"): p for p in ET.parse(path).getroot().findall("package")}
    failed = False
    for name, floor in FLOORS.items():
        package = packages.get(f"{ROOT}/{name}")
        got = line_coverage(package) if package is not None else 0.0
        if got < floor:
            print(f"FAIL {name}: {got:.1f}% is below its floor of {floor}%")
            failed = True
        else:
            print(f"ok   {name}: {got:.1f}% (floor {floor}%)")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1] if len(sys.argv) > 1 else REPORT))
