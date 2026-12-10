#!/usr/bin/env bash
# Bring upstream (Galaxy-rio/GraceLauncher) master into this fork's master through a PR.
#
#   bash scripts/sync-upstream.sh            start a sync: branch, merge, build, push, open PR
#   bash scripts/sync-upstream.sh --finish   after resolving conflicts and committing: build, push, open PR
#
# Merge the PR it opens with "Create a merge commit", never squash. A squashed sync
# hides upstream's history from git, and every later sync conflicts again.
set -euo pipefail

UPSTREAM_REMOTE=${UPSTREAM_REMOTE:-upstream}
FORK_REMOTE=${FORK_REMOTE:-origin}
BRANCH_BASE=master

cd "$(git rev-parse --show-toplevel)"

die() { echo "error: $*" >&2; exit 1; }

build_and_test() {
    if [[ ! -f flake.nix ]]; then
        echo "No flake.nix on this branch; skipping the build. Build it yourself before merging." >&2
        return
    fi
    echo "Building and running unit tests..."
    nix develop --command bash ./gradlew :app:testDebugUnitTest :app:assembleDebug
}

open_pr() {
    local branch upstream_sha
    branch=$(git branch --show-current)
    upstream_sha=$(git rev-parse --short "$UPSTREAM_REMOTE/$BRANCH_BASE")
    git push -u "$FORK_REMOTE" "$branch"
    gh pr create --repo "$(git remote get-url "$FORK_REMOTE" | sed -E 's#.*github.com[:/]##; s#\.git$##')" \
        --base "$BRANCH_BASE" --head "$branch" \
        --title "Sync with upstream ($upstream_sha)" \
        --body "- Merges upstream $BRANCH_BASE at $upstream_sha into the fork
- Unit tests and a debug build ran locally before this PR was opened
- Merge with \"Create a merge commit\", not squash, so the next sync starts from here"
}

[[ -z $(git status --porcelain) ]] || die "the working tree has changes; commit or stash them first"
git remote get-url "$UPSTREAM_REMOTE" >/dev/null 2>&1 || die "no '$UPSTREAM_REMOTE' remote"

# Remember conflict resolutions so the same conflict never has to be solved twice.
git config rerere.enabled true

if [[ ${1:-} == --finish ]]; then
    [[ $(git branch --show-current) == sync/* ]] || die "--finish runs on a sync/* branch"
    git rev-parse -q --verify MERGE_HEAD >/dev/null && die "the merge isn't committed yet"
    build_and_test
    open_pr
    exit
fi

git fetch --multiple "$UPSTREAM_REMOTE" "$FORK_REMOTE"

if git merge-base --is-ancestor "$UPSTREAM_REMOTE/$BRANCH_BASE" "$FORK_REMOTE/$BRANCH_BASE"; then
    echo "Already up to date with $UPSTREAM_REMOTE/$BRANCH_BASE."
    exit
fi

branch="sync/upstream-$(date +%F)"
git rev-parse -q --verify "refs/heads/$branch" >/dev/null && die "branch $branch already exists"
git switch -c "$branch" "$FORK_REMOTE/$BRANCH_BASE"

echo "Upstream commits coming in:"
git log --oneline "$FORK_REMOTE/$BRANCH_BASE..$UPSTREAM_REMOTE/$BRANCH_BASE"

if ! git merge --no-edit -m "Merge $UPSTREAM_REMOTE/$BRANCH_BASE into $BRANCH_BASE" "$UPSTREAM_REMOTE/$BRANCH_BASE"; then
    echo
    unresolved=$(git rerere remaining)
    if [[ -n $unresolved ]]; then
        echo "Resolve these conflicts:"
        echo "$unresolved" | sed "s/^/  /"
    fi
    echo "Any conflict already solved in an earlier sync was filled in by rerere: check it with 'git diff'."
    echo "Then: git add <files> && git commit --no-edit && bash scripts/sync-upstream.sh --finish"
    exit 1
fi

build_and_test
open_pr
