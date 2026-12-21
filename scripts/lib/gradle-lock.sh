# gradle-lock.sh — sourced by scripts/local-ci.sh and scripts/store-screenshots.sh.
#
# Several worktrees share ONE Gradle home volume (unraidcontrol-gradle). Two
# containers on it at the same time collide ("Timeout waiting to lock journal
# cache", exit 137). This file serialises them with an exclusive flock(1) on a
# lock file named after the volume, taken before any container starts.
#
#   LOCAL_CI_LOCK       lock file (default: ${XDG_RUNTIME_DIR:-/tmp}/unraidcontrol-gradle.lock)
#   LOCAL_CI_LOCK_WAIT  seconds to wait for the lock (default 3600)
#
# The holder (worktree, PID, start time) is written to "<lock>.holder" and
# printed to whoever has to wait. The lock is an fd-held flock, so it is
# released on every exit path (including kill); the EXIT/signal trap also
# removes the holder file and our container. Child commands must be started
# with gradle_lock_run so they do not inherit (and keep alive) the lock fd.
#
# Usage: gradle_lock_acquire "$REPO"   # sets GRADLE_LOCK_CONTAINER
#        gradle_lock_run <command...>  # runs it, lock fd closed in the child

gradle_lock_acquire() {
  local repo="$1" wait_s="${LOCAL_CI_LOCK_WAIT:-3600}" holder
  command -v flock >/dev/null || { echo "ERROR: flock not found on PATH" >&2; exit 1; }

  GRADLE_LOCK_FILE="${LOCAL_CI_LOCK:-${XDG_RUNTIME_DIR:-/tmp}/unraidcontrol-gradle.lock}"
  GRADLE_LOCK_HOLDER_FILE="${GRADLE_LOCK_FILE}.holder"
  GRADLE_LOCK_CONTAINER="unraidcontrol-localci-$(basename "${repo}" | tr 'A-Z' 'a-z' | tr -c 'a-z0-9_.\n-' '_')"
  GRADLE_LOCK_CHILD=""

  exec {GRADLE_LOCK_FD}>>"${GRADLE_LOCK_FILE}"
  if ! flock -n "${GRADLE_LOCK_FD}"; then
    holder="$(cat "${GRADLE_LOCK_HOLDER_FILE}" 2>/dev/null || true)"
    echo "==> Waiting for the shared Gradle volume lock (${GRADLE_LOCK_FILE}), up to ${wait_s}s."
    echo "    Held by: ${holder:-unknown (holder file not written yet)}"
    if ! flock -w "${wait_s}" "${GRADLE_LOCK_FD}"; then
      holder="$(cat "${GRADLE_LOCK_HOLDER_FILE}" 2>/dev/null || true)"
      echo "ERROR: gave up after ${wait_s}s waiting for ${GRADLE_LOCK_FILE}." >&2
      echo "       Held by: ${holder:-unknown}" >&2
      exit 1
    fi
  fi

  # We hold the lock: the side file and a same-named container are ours.
  trap gradle_lock_cleanup EXIT
  trap 'exit 129' HUP
  trap 'exit 130' INT
  trap 'exit 143' TERM
  echo "worktree=${repo} pid=$$ started=$(date -u +%Y-%m-%dT%H:%M:%SZ)" >"${GRADLE_LOCK_HOLDER_FILE}"
  command -v docker >/dev/null && docker rm -f "${GRADLE_LOCK_CONTAINER}" >/dev/null 2>&1 || true
}

# Run a command in the background with the lock fd closed, and wait for it, so
# a TERM/INT/HUP reaches our trap at once instead of after the child ends.
gradle_lock_run() {
  "$@" {GRADLE_LOCK_FD}>&- &
  GRADLE_LOCK_CHILD=$!
  local rc=0
  wait "${GRADLE_LOCK_CHILD}" || rc=$?
  GRADLE_LOCK_CHILD=""
  return "${rc}"
}

gradle_lock_cleanup() {
  trap '' HUP INT TERM
  if [[ -n "${GRADLE_LOCK_CHILD:-}" ]]; then
    kill "${GRADLE_LOCK_CHILD}" 2>/dev/null || true
    command -v docker >/dev/null && docker rm -f "${GRADLE_LOCK_CONTAINER}" >/dev/null 2>&1 || true
  fi
  rm -f "${GRADLE_LOCK_HOLDER_FILE}"
}
