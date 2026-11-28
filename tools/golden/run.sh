#!/usr/bin/env bash
# Regenerates app/src/test/resources/golden/prompt.json from the RN app's own code.
# Usage: tools/golden/run.sh [path-to-RN-checkout]   (default: ../Bucket)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
next="$(cd "$here/../.." && pwd)"
rn="$(cd "${1:-$next/../Bucket}" && pwd)"
tmp="$rn/__tests__/zzGoldenPrompt.test.ts"
trap 'rm -f "$tmp"' EXIT
cp "$here/goldenPrompt.test.ts" "$tmp"
mkdir -p "$next/app/src/test/resources/golden"
(cd "$rn" && GOLDEN_OUT="$next/app/src/test/resources/golden/prompt.json" npx jest __tests__/zzGoldenPrompt --silent)
echo "wrote $next/app/src/test/resources/golden/prompt.json"
