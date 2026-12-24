#!/usr/bin/env python3
"""Check selected Gemel public JVM descriptors in exact published artifacts."""

import argparse
import difflib
import pathlib
import re
import subprocess
import tempfile
import zipfile

SHARED = (
    "AdapterExchange", "AdapterResponse", "Attachment", "Candidate", "ChatSession", "GeminiBackend", "GeminiGuest", "GenerationOptions",
    "GuestTiming", "Model", "ModelOutput", "OpenAiAdapter", "OpenAiPolicy", "OpenAiRateLimit",
    "ProtocolMismatch", "RequestFailed", "SuggestionGroupsKt", "ToolAdapter", "ToolValidation", "Turn",
)
ROOT = pathlib.Path(__file__).resolve().parents[1]


def describe(jar, names):
    lines = []
    for name in sorted(names):
        cls = f"gemel.{name}"
        result = subprocess.run(
            ["javap", "-classpath", str(jar), "-public", "-s", cls],
            capture_output=True, text=True,
        )
        if result.returncode:
            raise SystemExit(f"{cls} in {jar}: {result.stderr.strip()}")
        result = result.stdout.splitlines()
        header = next(line.rstrip(" {") for line in result if line.startswith("public "))
        members = []
        for idx, declaration in enumerate(result[:-1]):
            decl = declaration.strip()
            descriptor = result[idx + 1].strip()
            if not descriptor.startswith("descriptor: ") or not decl.startswith("public "):
                continue
            if " suggestionArtifacts(" in decl or re.search(r"\baccess\$", decl) or re.search(r"\$gemel(?:_kotlin|_android)?\b", decl):
                continue  # JVM bridges and Kotlin internal members, not documented entry points.
            members.append(f"  {decl} {descriptor}")
        lines.extend((header, *sorted(members), ""))
    return "\n".join(lines)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("jar", type=pathlib.Path)
    cli.add_argument("aar", type=pathlib.Path)
    cli.add_argument("--print", choices=("jvm", "android"), help="Print one reviewable ABI snapshot to stdout.")
    args = cli.parse_args()
    with tempfile.TemporaryDirectory() as work:
        android_jar = pathlib.Path(work) / "classes.jar"
        with zipfile.ZipFile(args.aar) as aar:
            android_jar.write_bytes(aar.read("classes.jar"))
        current = {
            "jvm": describe(args.jar, (*SHARED, "OpenAiServer")),
            "android": describe(android_jar, (*SHARED, "EmbeddedOpenAiServer")),
        }
    if args.print:
        print(current[args.print], end="")
        return 0
    mismatches = 0
    for platform, actual in current.items():
        snapshot = ROOT / "config" / "abi" / f"{platform}.txt"
        expected = snapshot.read_text()
        if actual != expected:
            mismatches += 1
            print("".join(difflib.unified_diff(expected.splitlines(True), actual.splitlines(True),
                                               fromfile=str(snapshot), tofile=f"built:{platform}")), end="")
        else:
            print(f"PASS {platform}: selected public ABI matches the documented API")
    if mismatches:
        print("Review public API changes and migration instructions before intentionally updating the snapshots.")
    return int(mismatches != 0)


if __name__ == "__main__":
    raise SystemExit(main())
