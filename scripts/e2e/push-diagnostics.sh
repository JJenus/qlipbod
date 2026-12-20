#!/usr/bin/env bash
# Push a redacted results folder to the `diagnostics` branch from CI (needs GITHUB_TOKEN and GITHUB_REPOSITORY).
# usage: push-diagnostics.sh <results-dir> <label>
set -euo pipefail
SRC="${1:?results dir}"; LABEL="${2:?label}"
NAME="ci-${GITHUB_RUN_ID:-local}-${LABEL}"
URL="https://x-access-token:${GITHUB_TOKEN:?GITHUB_TOKEN}@github.com/${GITHUB_REPOSITORY:?GITHUB_REPOSITORY}.git"
for attempt in 1 2 3 4 5 6; do
  TMP="$(mktemp -d)"
  if ! git clone -q --depth 1 --branch diagnostics "$URL" "$TMP" 2>/dev/null; then
    git init -q "$TMP"; git -C "$TMP" remote add origin "$URL"; git -C "$TMP" checkout -q --orphan diagnostics
  fi
  mkdir -p "$TMP/$NAME"; cp -R "$SRC"/. "$TMP/$NAME/"
  git -C "$TMP" add -A
  git -C "$TMP" -c user.name="github-actions" -c user.email="actions@users.noreply.github.com" commit -q -m "diagnostics: $NAME"
  if git -C "$TMP" push -q origin diagnostics 2>/dev/null; then echo "pushed diagnostics/$NAME"; rm -rf "$TMP"; exit 0; fi
  rm -rf "$TMP"; sleep $((attempt * 3))   # several matrix jobs push to the same branch; retry on conflict
done
echo "could not push diagnostics/$NAME" >&2
exit 1
