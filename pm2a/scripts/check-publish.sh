#!/bin/sh
# check-publish.sh [<since-ref>] : the gate before anything of PortMaster2Android is pushed to a public or shared remote (GitHub). Exit 0 = clean, 1 = fix first.
#
# Rule 1, no AI attribution: no commit in <since-ref>..HEAD may have an AI author or committer, a Co-Authored-By trailer naming an AI tool or its vendor,
#   or a "Generated with" line (Claude, Anthropic, Codex, OpenAI, ChatGPT, GPT, Copilot, Gemini, Cursor, Devin, ...). The person who submits a change is its
#   author; tools are not contributors.
# Rule 2, no private data: no file changed since <since-ref> may contain a LAN address, a local home or mount path, an assistant's work folder,
#   an adb-over-network address or a personal e-mail.
# Rule 3, no binaries and no large files: no file changed since <since-ref> may be a built or packaged binary (.so, .apk, .aab, .jar, .aar, .keystore,
#   .jks, .zip, .7z) or be over 10 MB. Game data and port binaries stay in the work folder, outside the repository.
#
# <since-ref> defaults to the merge base with upstream/main (PortMaster-New, when that remote is set) or else origin/main: PortMaster's history is
# upstream's, and only this project's own commits are checked. pm2a/scripts/install-hooks.sh runs this before every push.
set -u
cd "$(git rev-parse --show-toplevel)" || exit 1
since="${1:-$(git merge-base HEAD upstream/main 2>/dev/null || git merge-base HEAD origin/main 2>/dev/null)}"
[ -n "$since" ] || { echo "check-publish: no <since-ref>, and neither upstream/main nor origin/main to take the merge base from"; exit 1; }
# a <since-ref> git does not know would make every step below find nothing and the check pass
git rev-parse -q --verify "$since^{commit}" >/dev/null || { echo "check-publish: $since is not a commit"; exit 1; }
fail=0
AI='claude|anthropic|codex|openai|chatgpt|gpt-[0-9]|copilot|gemini|cursor|devin|aider|windsurf|noreply@anthropic'

# Rule 1: authors, committers, trailers
bad=$(git log "$since"..HEAD --format='%h %an <%ae> | %cn <%ce>' | grep -iE "$AI")
[ -n "$bad" ] && { echo "AI author/committer:"; echo "$bad"; fail=1; }
bad=$(git log "$since"..HEAD --format='@@%h%n%B' | awk '/^@@/{h=substr($0,3); next} {print h": "$0}' | grep -iE "^[0-9a-f]+: *(co-authored-by|signed-off-by|generated[- ]with|assisted[- ]by|with[- ]the[- ]help[- ]of).*($AI)|🤖" )
[ -n "$bad" ] && { echo "AI trailer in a commit message:"; echo "$bad"; fail=1; }

# Rule 2: private data in the changed files (their current contents)
PRIV='192\.168\.[0-9]+\.[0-9]+|(^|[^0-9.])10\.[0-9]+\.[0-9]+\.[0-9]+|172\.(1[6-9]|2[0-9]|3[01])\.[0-9]+\.[0-9]+|/home/[a-z_][a-z0-9_-]*/|/Users/[A-Za-z]|[Cc]:\\Users\\|/sessions/[a-z]|\.claude/(jobs|projects)|:5555\b|\.ts\.net|@gmail\.com|@yahoo\.|@outlook\.|@hotmail\.'
# -z: names as they are (without it git quotes a name with a non-ASCII character, which grep then cannot open)
hits=$(git diff -z --name-only --diff-filter=d "$since" HEAD -- . ':!pm2a/scripts/check-publish.sh' ':!pm2a/scripts/install-hooks.sh' \
    | xargs -0 grep -HnIE "$PRIV" 2>/dev/null | grep -vE '127\.0\.0\.1|0\.0\.0\.0')
[ -n "$hits" ] && { echo "private data in changed files (replace with a placeholder such as <work dir> or <device ip>):"; echo "$hits" | cut -c1-200; fail=1; }

# Rule 3: binaries and large files among the changed files
bins=$(git diff --name-only --diff-filter=d "$since" HEAD | grep -iE '\.(so|apk|aab|jar|aar|keystore|jks|zip|7z)$')
[ -n "$bins" ] && { echo "binaries in changed files (build them from source; keep game data in the work folder):"; echo "$bins"; fail=1; }
big=$(git diff -z --name-only --diff-filter=d "$since" HEAD | xargs -0 -r ls -ln 2>/dev/null | awk '$5 > 10485760 {print $5" bytes: "$NF}')
[ -n "$big" ] && { echo "files over 10 MB in changed files:"; echo "$big"; fail=1; }

[ $fail = 0 ] && echo "check-publish: clean ($since..HEAD: no AI attribution, no private data, no binaries or large files in changed files)"
exit $fail
