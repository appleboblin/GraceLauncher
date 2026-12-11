#!/usr/bin/env bash
# Bring upstream (Galaxy-rio/GraceLauncher) master into this fork through a PR.
#
# The fork keeps two branches: master is an untouched copy of upstream (protected,
# only ever fast-forwarded), and main is upstream plus the fork's features.
# This script fast-forwards the fork's master, then merges upstream master into main.
#
#   bash scripts/sync-upstream.sh            start a sync: branch, merge, build, push, open PR
#   bash scripts/sync-upstream.sh --finish   resume on the sync branch after resolving conflicts
#                                            or fixing the build: build, push, open PR
#
# Merge the PR it opens with "Create a merge commit", never squash. A squashed sync
# hides upstream's history from git, and every later sync conflicts again.
set -euo pipefail

UPSTREAM_REMOTE=${UPSTREAM_REMOTE:-upstream}
FORK_REMOTE=${FORK_REMOTE:-origin}
UPSTREAM_BRANCH=master   # upstream's branch, mirrored as the fork's master
FORK_BRANCH=main         # the fork's own main branch; sync PRs target it

cd "$(git rev-parse --show-toplevel)"

die() { echo "error: $*" >&2; exit 1; }

build_and_test() {
    if [[ ! -f flake.nix ]]; then
        echo "No flake.nix on this branch; skipping the build. Build it yourself before merging." >&2
        return
    fi
    command -v nix >/dev/null || die "nix isn't installed; install it, or build it yourself, push this branch and open the PR yourself"
    echo "Building and running unit tests..."
    nix develop --command bash ./gradlew :app:testDebugUnitTest :app:assembleDebug \
        || die "the build or tests failed; fix them on this branch, commit, then run with --finish"
}

# The upstream commit this branch merged: the second parent of its newest upstream
# merge. Build fixes may be committed on top of that merge.
merged_upstream_sha() {
    local merge
    for merge in $(git rev-list --merges --first-parent "$FORK_REMOTE/$FORK_BRANCH..HEAD"); do
        if git merge-base --is-ancestor "$merge^2" "$UPSTREAM_REMOTE/$UPSTREAM_BRANCH"; then
            git rev-parse --short "$merge^2"
            return
        fi
    done
    return 1
}

fork_repo() {
    git remote get-url "$FORK_REMOTE" \
        | sed -E 's#^.*github\.com(:[0-9]+)?[:/]##; s#/+$##; s#\.git$##'
}

open_pr() {
    local branch sha
    branch=$(git branch --show-current)
    sha=$1
    command -v gh >/dev/null || die "gh isn't installed; push $branch and open the PR yourself"
    # Push to a branch of the same name, never to whatever the branch tracks.
    git push -u "$FORK_REMOTE" "HEAD:refs/heads/$branch"
    gh pr create --repo "$(fork_repo)" \
        --base "$FORK_BRANCH" --head "$branch" \
        --title "Sync with upstream ($sha)" \
        --body "- Merges upstream $UPSTREAM_BRANCH at $sha into $FORK_BRANCH
- Unit tests and a debug build ran locally before this PR was opened
- Merge with \"Create a merge commit\", not squash, so the next sync starts from here"
}

git remote get-url "$UPSTREAM_REMOTE" >/dev/null 2>&1 || die "no '$UPSTREAM_REMOTE' remote"

# Remember conflict resolutions so the same conflict never has to be solved twice.
git config rerere.enabled true

if [[ ${1:-} == --finish ]]; then
    [[ $(git branch --show-current) == sync/* ]] || die "--finish runs on a sync/* branch"
    git rev-parse -q --verify MERGE_HEAD >/dev/null \
        && die "the merge isn't committed yet: git add the resolved files, then git commit --no-edit"
    [[ -z $(git status --porcelain) ]] || die "the working tree has changes; commit them first"
    sha=$(merged_upstream_sha) || die "this branch has no merge of $UPSTREAM_REMOTE/$UPSTREAM_BRANCH on top of $FORK_REMOTE/$FORK_BRANCH"
    build_and_test
    open_pr "$sha"
    exit
fi

[[ -z $(git status --porcelain) ]] || die "the working tree has changes; commit or stash them first"

git fetch --multiple "$UPSTREAM_REMOTE" "$FORK_REMOTE"

# Keep the fork's master an exact copy of upstream. A fast-forward only: this fails
# rather than overwrite anything if master ever gained its own commits.
if ! git push "$FORK_REMOTE" "$UPSTREAM_REMOTE/$UPSTREAM_BRANCH:refs/heads/$UPSTREAM_BRANCH"; then
    echo "warning: couldn't fast-forward $FORK_REMOTE/$UPSTREAM_BRANCH to upstream; continuing with $FORK_BRANCH" >&2
fi

if git merge-base --is-ancestor "$UPSTREAM_REMOTE/$UPSTREAM_BRANCH" "$FORK_REMOTE/$FORK_BRANCH"; then
    echo "Already up to date with $UPSTREAM_REMOTE/$UPSTREAM_BRANCH."
    exit
fi

sha=$(git rev-parse --short "$UPSTREAM_REMOTE/$UPSTREAM_BRANCH")
branch="sync/upstream-$sha"
git rev-parse -q --verify "refs/heads/$branch" >/dev/null \
    && die "branch $branch already exists: switch to it and run with --finish, or delete it to start over"
git rev-parse -q --verify "refs/remotes/$FORK_REMOTE/$branch" >/dev/null \
    && die "$FORK_REMOTE already has $branch: check it out and run with --finish, or delete it there to start over"
# --no-track: the branch must not track main, or a plain git push could land on main.
git switch --no-track -c "$branch" "$FORK_REMOTE/$FORK_BRANCH"

echo "Upstream commits coming in:"
git log --oneline "$FORK_REMOTE/$FORK_BRANCH..$UPSTREAM_REMOTE/$UPSTREAM_BRANCH"

# --no-ff: always a merge commit, also when merge.ff=only is configured.
if ! git merge --no-ff --no-edit -m "Merge $UPSTREAM_REMOTE/$UPSTREAM_BRANCH ($sha) into $FORK_BRANCH" "$UPSTREAM_REMOTE/$UPSTREAM_BRANCH"; then
    git rev-parse -q --verify MERGE_HEAD >/dev/null || die "the merge failed without conflicts; see the message above"
    echo
    unmerged=$(git diff --name-only --diff-filter=U)
    remaining=$(git rerere remaining)
    echo "Conflicted files:"
    while IFS= read -r f; do
        if grep -qxF -- "$f" <<<"$remaining"; then
            echo "  $f    (resolve by hand)"
        else
            echo "  $f    (filled in from an earlier sync by rerere; check it)"
        fi
    done <<<"$unmerged"
    echo "Then: git add the files above, git commit --no-edit, and run: bash scripts/sync-upstream.sh --finish"
    exit 1
fi

build_and_test
open_pr "$sha"
