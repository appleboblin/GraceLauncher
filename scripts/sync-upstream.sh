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
# Full remote-tracking refs: a local branch named e.g. "upstream/master" must never
# stand in for the real one, or master could be fast-forwarded to the fork's commits.
UPSTREAM_REF="refs/remotes/$UPSTREAM_REMOTE/$UPSTREAM_BRANCH"
FORK_REF="refs/remotes/$FORK_REMOTE/$FORK_BRANCH"
master_failed=0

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
    for merge in $(git rev-list --merges --first-parent "$FORK_REF..HEAD"); do
        if git merge-base --is-ancestor "$merge^2" "$UPSTREAM_REF"; then
            git rev-parse --short "$merge^2"
            return
        fi
    done
    return 1
}

# Whether a conflicted file is binary: git's numstat between our and their version
# shows "-" for binary files. Diffing by path applies .gitattributes (e.g. "*.png binary").
is_binary_conflict() {
    git ls-files -u -- "$1" | awk '$3 == 2 { ours = 1 } $3 == 3 { theirs = 1 } END { exit !(ours && theirs) }' \
        || return 1
    [[ $(git diff --numstat HEAD MERGE_HEAD -- "$1" | cut -f1) == - ]]
}

# Fetch exactly the two branches the sync needs, into their remote-tracking refs. Explicit
# refspecs also work in a single-branch clone, whose fetch config leaves main out.
fetch_refs() {
    git fetch "$UPSTREAM_REMOTE" "+refs/heads/$UPSTREAM_BRANCH:$UPSTREAM_REF" \
        && git fetch "$FORK_REMOTE" "+refs/heads/$FORK_BRANCH:$FORK_REF"
}

fork_repo() {
    git remote get-url "$FORK_REMOTE" \
        | sed -E 's#^.*github\.com(:[0-9]+)?[:/]##; s#/+$##; s#\.git$##'
}

# Keep the fork's master an exact copy of upstream. A fast-forward only: this fails
# rather than overwrite anything if master ever gained its own commits. A failure is
# remembered so the run ends with an error, and --finish tries again.
sync_master() {
    if ! git push "$FORK_REMOTE" "$UPSTREAM_REF:refs/heads/$UPSTREAM_BRANCH"; then
        echo "warning: couldn't fast-forward $FORK_REMOTE/$UPSTREAM_BRANCH to upstream; continuing with $FORK_BRANCH" >&2
        master_failed=1
    fi
}

# Ends the run, failing if master couldn't be fast-forwarded.
finish_run() {
    if (( master_failed )); then
        echo "error: $FORK_REMOTE/$UPSTREAM_BRANCH couldn't be brought up to date with upstream (see the warning above);" \
            "fix that, then run again (or with --finish on the sync branch)" >&2
        exit 1
    fi
    exit 0
}

open_pr() {
    local branch sha repo existing
    branch=$(git branch --show-current)
    sha=$1
    command -v gh >/dev/null || die "gh isn't installed; push $branch and open the PR yourself"
    repo=$(fork_repo)
    # Push to a branch of the same name, never to whatever the branch tracks.
    git push -u "$FORK_REMOTE" "HEAD:refs/heads/$branch"
    # Resuming with --finish after the PR was opened: the push above updated it.
    existing=$(gh pr list --repo "$repo" --head "$branch" --state open --json url --jq '.[0].url // empty') \
        || die "couldn't check for an open PR from $branch; open it yourself if there isn't one"
    if [[ -n $existing ]]; then
        echo "Pushed to the open PR: $existing"
        return
    fi
    gh pr create --repo "$repo" \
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
    # Fetch before checking the branch: this clone's remote-tracking refs may be missing or
    # stale. Offline, carry on with the last fetched refs so the fixes still get pushed.
    fetched=1
    if ! fetch_refs; then
        echo "warning: couldn't fetch $UPSTREAM_REMOTE/$UPSTREAM_BRANCH and $FORK_REMOTE/$FORK_BRANCH; using the last fetched copies" >&2
        fetched=0
    fi
    sha=$(merged_upstream_sha) \
        || die "this branch has no merge of $UPSTREAM_REMOTE/$UPSTREAM_BRANCH on top of $FORK_REMOTE/$FORK_BRANCH (or those weren't fetched)"
    build_and_test
    # Retry master in case the first run couldn't fast-forward it.
    if (( fetched )); then
        sync_master
    else
        echo "warning: $FORK_REMOTE/$UPSTREAM_BRANCH wasn't checked, since upstream couldn't be fetched" >&2
        master_failed=1
    fi
    open_pr "$sha"
    finish_run
fi

[[ -z $(git status --porcelain) ]] || die "the working tree has changes; commit or stash them first"

fetch_refs || die "couldn't fetch $UPSTREAM_REMOTE/$UPSTREAM_BRANCH and $FORK_REMOTE/$FORK_BRANCH"

sync_master

if git merge-base --is-ancestor "$UPSTREAM_REF" "$FORK_REF"; then
    echo "Already up to date with $UPSTREAM_REMOTE/$UPSTREAM_BRANCH."
    finish_run
fi

sha=$(git rev-parse --short "$UPSTREAM_REF")
branch="sync/upstream-$sha"
git rev-parse -q --verify "refs/heads/$branch" >/dev/null \
    && die "branch $branch already exists: switch to it and run with --finish, or delete it to start over"
# Ask the fork itself: the local remote-tracking ref can be stale (fetch doesn't prune)
# or missing (a single-branch clone).
if git ls-remote --exit-code --heads "$FORK_REMOTE" "refs/heads/$branch" >/dev/null; then
    die "$FORK_REMOTE already has $branch: fetch and check it out, then run with --finish, or delete it there to start over"
else
    status=$?
    (( status == 2 )) || die "couldn't check $FORK_REMOTE for $branch (git ls-remote exited $status)"
fi
# --no-track: the branch must not track main, or a plain git push could land on main.
git switch --no-track -c "$branch" "$FORK_REF"

echo "Upstream commits coming in:"
git log --oneline "$FORK_REF..$UPSTREAM_REF"

# --no-ff: always a merge commit, also when merge.ff=only is configured.
if ! git merge --no-ff --no-edit -m "Merge $UPSTREAM_REMOTE/$UPSTREAM_BRANCH ($sha) into $FORK_BRANCH" "$UPSTREAM_REF"; then
    git rev-parse -q --verify MERGE_HEAD >/dev/null || die "the merge failed without conflicts; see the message above"
    echo
    unmerged=$(git diff --name-only --diff-filter=U)
    remaining=$(git rerere remaining)
    echo "Conflicted files:"
    while IFS= read -r f; do
        if grep -qxF -- "$f" <<<"$remaining"; then
            echo "  $f    (resolve by hand)"
        elif is_binary_conflict "$f"; then
            # rerere neither records nor lists binary files: the fork's copy is still there.
            echo "  $f    (binary: still the fork's copy; pick a version with git checkout --ours or --theirs)"
        else
            echo "  $f    (filled in from an earlier sync by rerere; check it)"
        fi
    done <<<"$unmerged"
    echo "Then: git add the files above, git commit --no-edit, and run: bash scripts/sync-upstream.sh --finish"
    exit 1
fi

build_and_test
open_pr "$sha"
finish_run
