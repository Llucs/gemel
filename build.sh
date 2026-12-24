#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
cache="${XDG_CACHE_HOME:-$HOME/.cache}/gemel-kotlin"
mkdir -p "$cache" build
get(){ local group=$1 name=$2 version=$3; local file="$cache/$name-$version.jar"; if [[ ! -s "$file" ]]; then curl --retry 2 -fsSL "https://repo.maven.apache.org/maven2/${group//.//}/$name/$version/$name-$version.jar" -o "$file.part"; mv "$file.part" "$file"; fi; printf '%s' "$file"; }
kotlin=2.1.21
compiler=$(get org.jetbrains.kotlin kotlin-compiler-embeddable "$kotlin")
stdlib=$(get org.jetbrains.kotlin kotlin-stdlib "$kotlin")
compiler_cp="$compiler:$stdlib:$(get org.jetbrains.kotlin kotlin-script-runtime "$kotlin"):$(get org.jetbrains.kotlin kotlin-reflect 1.6.10):$(get org.jetbrains.kotlin kotlin-daemon-embeddable "$kotlin"):$(get org.jetbrains.intellij.deps trove4j 1.0.20200330):$(get org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.8.0):$(get org.jetbrains annotations 13.0)"
json=$(get com.google.code.gson gson 2.13.2)
archive=$(get org.apache.commons commons-compress 1.28.0)
io=$(get commons-io commons-io 2.20.0)
lang=$(get org.apache.commons commons-lang3 3.18.0)
codec=$(get commons-codec commons-codec 1.19.0)
http=$(get com.squareup.okhttp3 okhttp 4.12.0)
okio=$(get com.squareup.okio okio-jvm 3.6.0)
html=$(get org.jsoup jsoup 1.21.1)
xz=$(get org.tukaani xz 1.10)
cp="$stdlib:$json:$archive:$io:$lang:$codec:$http:$okio:$html:$xz"
if [[ ${1:-} == deps ]]; then exit 0; fi
compile(){ java -cp "$compiler_cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 11 "$@"; }
compile -classpath "$cp" -d build/gemel-kotlin.jar src/main/kotlin/gemel/*.kt jvm/src/main/kotlin/gemel/*.kt
if [[ ${1:-} == test || ${1:-} == live || ${1:-} == live-stream || ${1:-} == live-file || ${1:-} == live-formats ]]; then
  compile -Xfriend-paths=build/gemel-kotlin.jar -classpath "build/gemel-kotlin.jar:$cp" -d build/tests.jar src/test/kotlin/gemel/*.kt
  java -cp "build/tests.jar:build/gemel-kotlin.jar:src/test/resources:$cp" gemel.TestMainKt "${1:-test}"
fi
