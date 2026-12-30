#!/usr/bin/env bash
# FastPaper - rebuild the native noise kernels for chunk generation (DivineMC dv0063, C2ME).
#
# Builds one shared library per target OS, each holding all ten x86_64 ISA variants, and copies it
# into paper-server/src/main/resources so it is packaged like the bundled libdeflate.
#
# Usage:  native/noise/build.sh [outdir]
#         CLANG=/path/to/clang native/noise/build.sh        (default: /c/Program Files/LLVM/bin/clang)
#
# The C is freestanding (-ffreestanding, own flibc.c) and linked with -nostdlib, so the Linux
# library needs no sysroot. -ffp-contract=off is load-bearing: the kernels reproduce this fork's
# rounding, which means no implicit fusion anywhere; the only FMAs are the explicit fmaf() calls
# that mirror Moonrise's Math.fma branch.
set -euo pipefail

# native Windows paths: MSYS does not translate paths handed to clang/ld.lld
npath() { ( cd "$1" && { pwd -W 2>/dev/null || pwd; } ); }
here="$(npath "$(dirname "${BASH_SOURCE[0]}")")"
repo="$(npath "$here/../..")"
src="$here/src"
out="${1:-$repo/paper-server/src/main/resources/io/papermc/paper/fastpaper/natives}"
work="${TMPDIR:-/tmp}/fastpaper-noise-build"
work="$(npath "$work" 2>/dev/null || echo "$work")"
mkdir -p "$work"
mkdir -p "$work"

if [ -z "${CLANG:-}" ]; then
    if [ -x "/c/Program Files/LLVM/bin/clang.exe" ]; then
        CLANG="/c/Program Files/LLVM/bin/clang.exe"
    else
        CLANG="$(command -v clang)"
    fi
fi
echo "clang: $CLANG"
"$CLANG" --version | head -1

# suffix:march:extra-flags - the ISA order must match fastpaper_noise_get_system_isa in system_isa_x86_64.c
variants=(
    "sse2:x86-64:"
    "sse4_2:x86-64-v2:"
    "avx:sandybridge:"
    "avx2:haswell:-mno-gather -mno-scatter"
    "avx2vnni:alderlake:"
    "avx512skx:skylake-avx512:-mno-gather -mno-scatter"
    "avx512icl:icelake-server:"
    "avx512spr:sapphirerapids:"
    "avx10_2dmr:diamondrapids:"
    "avx10_2nvl:novalake:"
)

common=(
    -O3 -std=c23 -fno-math-errno -mprefer-vector-width=512 -ffp-contract=off
    -mno-stack-arg-probe -mstack-alignment=64 -mstackrealign
    -ffreestanding -fno-stack-protector -fno-asynchronous-unwind-tables
    -Wall -Wextra -Wpedantic
    -Wno-gnu-statement-expression -Wno-gnu-statement-expression-from-macro-expansion
    -Wno-unused-function -Wno-unused-parameter
    -I"$src"
)

build_target() {
    local target="$1" prefix="$2" ext="$3"
    local outfile="$4"
    local objs=()

    echo "== $target"
    for v in "${variants[@]}"; do
        local suffix="${v%%:*}"
        local rest="${v#*:}"
        local march="${rest%%:*}"
        local extra="${rest#*:}"
        local obj="$work/$prefix-$suffix.o"
        # shellcheck disable=SC2086
        "$CLANG" --target="$target" "${common[@]}" -march="$march" $extra -D UARCH_SUFFIX="$suffix" \
            -c "$src/exports_x86_64_$suffix.c" -o "$obj"
        objs+=("$obj")
    done
    local sys="$work/$prefix-system-isa.o"
    "$CLANG" --target="$target" "${common[@]}" -c "$src/system_isa_x86_64.c" -o "$sys"
    objs+=("$sys")
    local libc="$work/$prefix-flibc.o"
    "$CLANG" --target="$target" "${common[@]}" -c "$src/flibc.c" -o "$libc"
    objs+=("$libc")

    case "$prefix" in
        windows*) extra_link=(-Wl,--no-insert-timestamp) ;;
        *)        extra_link=() ;;
    esac
    "$CLANG" --target="$target" -shared -nostdlib -fuse-ld=lld "${extra_link[@]}" "${objs[@]}" -o "$outfile"
    ls -l "$outfile"
}

mkdir -p "$out/windows_x86_64" "$out/linux_x86_64"
build_target x86_64-pc-windows-gnu    windows-x86_64 dll "$out/windows_x86_64/fastpaper-noise.dll"
build_target x86_64-unknown-linux-gnu linux-x86_64   so  "$out/linux_x86_64/fastpaper-noise.so"

echo
echo "built:"
du -h "$out/windows_x86_64/fastpaper-noise.dll" "$out/linux_x86_64/fastpaper-noise.so"