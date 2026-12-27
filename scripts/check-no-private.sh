#!/bin/sh
# Refuses a tree that contains a file that must never be published.
#
# The backend's source is public. What is not: Apple's IMDAppleServices binary (Apple's copyright),
# the FairPlay certificates and keys, and the prebuilt libunicorn.so. Those live in the private
# bluesync-private repository, checked out at `private/` and gitignored here, and are copied into
# place at build time. This is the guard against one being committed anyway: by a forced add, a moved
# file, or a renamed copy. It runs as the pre-commit hook (`git config core.hooksPath .githooks`) and
# can be run by hand.

cd "$(git rev-parse --show-toplevel)" || exit 2

status=0

paths=$(git ls-files --cached | grep -E -i \
    -e '^private/' \
    -e 'IMDAppleServices' \
    -e '(^|/)certs/(legacy-)?fairplay/' \
    -e '(^|/)libunicorn[^/]*\.so$' \
    -e '\.(pem|key|p12|jks|keystore)$')
if [ -n "$paths" ]; then
    echo "check-no-private: these files belong in the private repository, not this one:" >&2
    echo "$paths" | sed 's/^/    /' >&2
    status=1
fi

# The same files under another name, among what is staged: an exact copy of anything in the private
# checkout's binaries and certs, a 64-bit Mach-O (Apple's binary), or a PEM private key.
staged=$(git diff --cached --name-only --diff-filter=ACMR)
if [ -n "$staged" ]; then
    known=''
    [ -d private ] && known=$(cd private && git ls-files -s 2>/dev/null |
        grep -E -i 'IMDAppleServices|prebuilt/|rustpush-certs/' | awk '{print $2}')
    # Each pipe below is read to its end: closing one early makes git print "unable to stream".
    found=$(echo "$staged" | while IFS= read -r f; do
        blob=$(git rev-parse -q --verify ":$f") || continue
        if [ -n "$known" ] && echo "$known" | grep -qx "$blob"; then echo "$f"; continue; fi
        magic=$(git cat-file blob "$blob" | { head -c 4; cat >/dev/null; } | od -An -tx1 | tr -d ' \n')
        if [ "$magic" = cffaedfe ]; then echo "$f"; continue; fi
        git cat-file blob "$blob" | grep -a -E -e '-----BEGIN ([A-Z]+ )?PRIVATE KEY-----' >/dev/null && echo "$f"
    done)
    found=$(echo "$found" | grep -v -x 'scripts/check-no-private.sh' | sed '/^$/d')
    if [ -n "$found" ]; then
        echo "check-no-private: these staged files are private binaries or keys:" >&2
        echo "$found" | sed 's/^/    /' >&2
        status=1
    fi
fi

[ "$status" -eq 0 ] || echo "check-no-private: nothing was committed." >&2
exit "$status"
