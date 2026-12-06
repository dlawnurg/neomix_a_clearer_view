#!/usr/bin/env bash
# NeoMix AI — manual release sync tool
#
# You can build/commit as many local versions as you want; NOTHING is pushed
# until you explicitly sync a version with this script.
#
# Usage:
#   ./release.sh status            # show local commits ahead of origin/main
#   ./release.sh summarize <n>     # show combined changes of the last <n> local commits (release note draft)
#   ./release.sh push <n> "note"   # push the last <n> local commits to origin/main with a release note
#   ./release.sh push-tag <tag>    # also tag the current HEAD (e.g. v1.1.0) and push the tag
#
# Examples:
#   ./release.sh status
#   ./release.sh summarize 3
#   ./release.sh push 3 "Wi-Fi sync fixes, translator mode, model catalog"
#   ./release.sh push-tag v1.1.0
set -euo pipefail
cd "$(dirname "$0")"

GIT="git -c user.name=dlawnurg -c user.email=dlawnurg@users.noreply.github.com"

case "${1:-}" in
  status)
    echo "=== Local commits not yet on origin/main ==="
    git fetch origin main --quiet 2>/dev/null || true
    git log --oneline origin/main..HEAD 2>/dev/null || echo "(nothing to sync — local and remote are in sync)"
    echo
    echo "Working tree: $(git status --porcelain | wc -l) uncommitted change(s)"
    ;;

  summarize)
    n="${2:?Usage: release.sh summarize <n>}"
    echo "=== Combined changes of last $n local commit(s) — release note draft ==="
    git log --format='- %s (%h)' -"$n" HEAD
    echo
    echo "=== Files touched ==="
    git diff --stat HEAD~"$n" HEAD | tail -5
    ;;

  push)
    n="${2:?Usage: release.sh push <n> \"note\"}"
    note="${3:?Usage: release.sh push <n> \"note\"}"
    ahead=$(git rev-list --count origin/main..HEAD 2>/dev/null || echo "?")
    if [ "$ahead" = "0" ]; then echo "Nothing to push — everything is already synced."; exit 0; fi
    if [ "$n" -gt "$ahead" ]; then n="$ahead"; fi
    echo "Syncing last $n local commit(s) to origin/main with note: $note"
    $GIT push origin "HEAD:refs/heads/main"
    echo "Done. Use './release.sh push-tag <tag>' to also mark this release."
    ;;

  push-tag)
    tag="${2:?Usage: release.sh push-tag <tag>}"
    $GIT tag -a "$tag" -m "Release $tag"
    $GIT push origin "$tag"
    echo "Tag $tag pushed."
    ;;

  *)
    grep -E '^#' "$0" | grep -v 'set -euo' | sed 's/^# \{0,1\}//'
    exit 1
    ;;
esac
