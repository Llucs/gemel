#!/usr/bin/env python3
"""Compare pinned source-analysis reports with a reviewed Kotlin production baseline."""

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


MODULES = ("", "jvm", "embedded", "android", "android-example")
SETTINGS = ("analysis.gradle.kts", "detekt.yml", "diktat.yml")
ANALYZERS = {"detekt": 2, "diktat": 1}
SCHEMA = 1


def sha(data):
    return hashlib.sha256(data).hexdigest()


def settings(root):
    return {name: sha((root / "config/quality" / name).read_bytes()) for name in SETTINGS}


def production(root):
    return {
        path.relative_to(root).as_posix(): path.read_bytes()
        for module in MODULES
        for path in sorted((root / module / "src/main").rglob("*.kt"))
    }


def normalized_message(text, path):
    # Detekt includes the absolute path in some file-level findings.
    return re.sub(r"'[^']*/" + re.escape(path) + r"'", f"'{path}'", text)


def findings(project, sources, reports, check_exits):
    by_file = {path: [] for path in sources}
    lines = {path: data.decode("utf-8").splitlines() for path, data in sources.items()}
    for tool, issues_exit in ANALYZERS.items():
        root = ET.parse(reports / f"{tool}.xml").getroot()
        if root.tag != "checkstyle":
            raise ValueError(f"{tool} did not return a Checkstyle report")
        total = len(root.findall("./file/error"))
        if check_exits:
            exit_code = int((reports / f"{tool}RegressionReport.exit").read_text())
            if exit_code != (issues_exit if total else 0):
                raise ValueError(f"{tool} exit code {exit_code} does not match its {total} reported findings")
        for entry in root.findall("file"):
            path = Path(entry.attrib["name"])
            if path.is_absolute():
                path = path.relative_to(project)
            path = path.as_posix()
            if path not in by_file:
                continue
            for finding in entry.findall("error"):
                line = int(finding.attrib.get("line", "0"))
                if line < 0 or line > len(lines[path]):
                    raise ValueError(f"{tool} report does not match {path}:{line}")
                source = lines[path][line - 1].strip() if line else ""
                message = normalized_message(finding.attrib["message"], path)
                rule = finding.attrib["source"]
                severity = finding.attrib["severity"]
                signature = sha(json.dumps((rule, severity, message, source), ensure_ascii=False).encode("utf-8"))
                by_file[path].append((f"{tool}:{signature}", tool, rule, line, message))
    return by_file


def snapshot(root, reports, version, settings_root):
    sources = production(root)
    if not sources:
        raise ValueError("no Kotlin production sources to baseline")
    observed = findings(root, sources, reports, check_exits=False)
    return {
        "schema": SCHEMA,
        "release": version,
        "settings": settings(settings_root),
        "files": {
            path: {"sha256": sha(data), "findings": dict(sorted(Counter(f[0] for f in observed[path]).items()))}
            for path, data in sources.items()
        },
    }


def check(root, reports, baseline):
    if baseline["schema"] != SCHEMA or baseline["settings"] != settings(root):
        raise ValueError("analyzer settings differ from the reviewed baseline; run full analysis and review a replacement baseline")
    sources = production(root)
    if not sources:
        raise ValueError("no Kotlin production sources to check")
    observed = findings(root, sources, reports, check_exits=True)
    saved = baseline["files"]
    changed = [path for path, data in sources.items() if sha(data) != saved.get(path, {}).get("sha256")]
    removed = len(set(saved) - set(sources))
    new_count = 0
    allowed_count = 0
    for path in changed:
        allowed = Counter(saved.get(path, {}).get("findings", {}))
        for fingerprint, tool, rule, line, message in observed[path]:
            if allowed[fingerprint] > 0:
                allowed[fingerprint] -= 1
                allowed_count += 1
            else:
                print(f"{path}:{line}: {tool} {rule}: {message}")
                new_count += 1
    print(
        f"Production quality regression vs {baseline['release']}: {len(changed)} changed/new files, "
        f"{removed} removed, {allowed_count} existing findings in checked files, {new_count} new/changed findings."
    )
    print("Unchanged files, tests and previously recorded findings are not a clean bill of health.")
    return int(new_count != 0)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("mode", choices=("check", "snapshot"))
    cli.add_argument("--root", type=Path, required=True)
    cli.add_argument("--reports", type=Path, required=True)
    cli.add_argument("--baseline", type=Path, required=True)
    cli.add_argument("--release", help="reviewed release ID for an explicit snapshot")
    cli.add_argument("--settings-root", type=Path, help="checkout with the reviewed analyzer task and configurations")
    args = cli.parse_args()
    root = args.root.resolve()
    try:
        if args.mode == "snapshot":
            if not args.release:
                cli.error("snapshot requires --release")
            result = snapshot(root, args.reports, args.release, args.settings_root or root)
            with args.baseline.open("x", encoding="utf-8") as output:
                json.dump(result, output, indent=2, sort_keys=True)
                output.write("\n")
            return 0
        return check(root, args.reports, json.loads(args.baseline.read_text(encoding="utf-8")))
    except (KeyError, OSError, ValueError, ET.ParseError) as error:
        print(f"Quality regression check failed: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
