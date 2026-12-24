#!/usr/bin/env bash
set -euo pipefail
if [[ $# -ne 4 ]]; then printf 'Usage: %s JDK_HOME R8_JAR LIBRARY_AAR DEPENDENCY_CLASSPATH\n' "$0" >&2; exit 2; fi
jdk=$1; r8=$2; aar=$3; dependencies=$4
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
unzip -p "$aar" classes.jar > "$work/aar.jar"
mkdir "$work/probe"
"$jdk/bin/javac" -encoding UTF-8 --release 11 -cp "$work/aar.jar:$dependencies" -d "$work/probe" "$(dirname "$0")/MinifiedWireProbe.java"
"$jdk/bin/jar" --create --file "$work/probe.jar" -C "$work/probe" .
printf '%s\n' '-keep public class MinifiedWireProbe { public static void main(java.lang.String[]); }' > "$work/keep.pro"
IFS=: read -r -a jars <<< "$dependencies"
classpath=(); for jar in "${jars[@]}"; do classpath+=(--classpath "$jar"); done
"$jdk/bin/java" -Xmx1200m -cp "$r8" com.android.tools.r8.R8 --release --classfile --lib "$jdk" "${classpath[@]}" --pg-conf "$work/keep.pro" --output "$work/optimized.jar" "$work/aar.jar" "$work/probe.jar"
"${JVM_UNDER_TEST:-$jdk/bin/java}" -cp "$work/optimized.jar:$dependencies" MinifiedWireProbe
