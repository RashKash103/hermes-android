#!/usr/bin/env bash
# Fails when the bridge's test coverage drops below its floors. Run from bridge/ after
#   go test -coverprofile=coverage.out ./...
# The fake gateway and fake-hermes are test tools and don't count. The packages that guard
# approvals, sign-in and the app socket have floors of their own. Raise a floor when coverage
# rises; lower one only with a reason in the commit.
set -euo pipefail
profile=${1:-coverage.out}
module=github.com/RashKash103/hermes-android/bridge

total_floor=70
declare -A floors=(
  [internal/proxy]=75
  [internal/auth]=85
  [internal/userauth]=90
  [internal/api]=75
  [internal/store]=80
  [internal/push]=80
)

percent() { # profile lines ("file:range statements count") -> covered statements percentage
  awk '{ total += $2; if ($3 > 0) covered += $2 }
       END { if (total == 0) print 0; else printf "%.1f\n", 100 * covered / total }'
}

failed=0
check() { # name, coverage, floor
  if awk -v c="$2" -v f="$3" 'BEGIN { exit !(c < f) }'; then
    echo "FAIL $1: ${2}% is below its floor of ${3}%"
    failed=1
  else
    echo "ok   $1: ${2}% (floor ${3}%)"
  fi
}

body=$(tail -n +2 "$profile")
check "bridge (without test tools)" "$(grep -v -e "/internal/fakegateway/" -e "/cmd/fake-hermes/" <<<"$body" | percent)" "$total_floor"
for pkg in "${!floors[@]}"; do
  got=$(grep "^$module/$pkg/[^/]*:" <<<"$body" | percent)
  check "$pkg" "$got" "${floors[$pkg]}"
done
exit $failed
