#!/bin/sh
# install-hooks.sh : installs this clone's git hooks for the publishing rules (pm2a/scripts/check-publish.sh):
#   pre-commit  refuses to commit a binary (.so, .apk, .aab, .jar, .aar, .keystore, .jks, .zip, .7z) or a file over 10 MB
#   commit-msg  refuses a message with an AI trailer (Co-Authored-By / Generated with ... Claude, Codex, Copilot, ...)
#   pre-push    runs check-publish.sh against the merge base with upstream/main (or origin/main) and refuses the push when it fails
# Run once per clone (hooks are not versioned by git). Existing hooks of the same name are kept as <hook>.local and still run first.
set -eu
hooks=$(git rev-parse --git-path hooks)
mkdir -p "$hooks"
for h in pre-commit commit-msg pre-push; do
    [ -f "$hooks/$h" ] && ! grep -q 'pm2a publishing rules' "$hooks/$h" && mv "$hooks/$h" "$hooks/$h.local"
done
cat > "$hooks/pre-commit" <<'HOOK'
#!/bin/sh
# pm2a publishing rules: no binaries and no large files in a commit (pm2a/scripts/check-publish.sh)
d=$(dirname "$0"); [ -x "$d/pre-commit.local" ] && { "$d/pre-commit.local" "$@" || exit 1; }
bad=$(git diff --cached --name-only --diff-filter=d | grep -iE '\.(so|apk|aab|jar|aar|keystore|jks|zip|7z)$')
[ -n "$bad" ] && { echo "pre-commit: binaries staged (pm2a publishing rules):"; echo "$bad"; exit 1; }
big=$(git diff --cached -z --name-only --diff-filter=d | xargs -0 -r ls -ln 2>/dev/null | awk '$5 > 10485760 {print $NF}')
[ -n "$big" ] && { echo "pre-commit: files over 10 MB staged (pm2a publishing rules):"; echo "$big"; exit 1; }
exit 0
HOOK
cat > "$hooks/commit-msg" <<'HOOK'
#!/bin/sh
# pm2a publishing rules: no AI attribution in commit messages (pm2a/scripts/check-publish.sh)
d=$(dirname "$0"); [ -x "$d/commit-msg.local" ] && { "$d/commit-msg.local" "$@" || exit 1; }
if grep -iqE '^ *(co-authored-by|signed-off-by|generated[- ]with|assisted[- ]by).*(claude|anthropic|codex|openai|chatgpt|gpt-[0-9]|copilot|gemini|cursor|devin|aider|windsurf)|🤖' "$1"; then
    echo "commit-msg: remove the AI trailer from the message (pm2a publishing rules)"; exit 1
fi
HOOK
cat > "$hooks/pre-push" <<'HOOK'
#!/bin/sh
# pm2a publishing rules: check-publish.sh before every push
d=$(dirname "$0"); [ -x "$d/pre-push.local" ] && { "$d/pre-push.local" "$@" || exit 1; }
exec sh "$(git rev-parse --show-toplevel)/pm2a/scripts/check-publish.sh"
HOOK
chmod +x "$hooks/pre-commit" "$hooks/commit-msg" "$hooks/pre-push"
echo "installed pre-commit, commit-msg and pre-push in $hooks"
