#!/usr/bin/env bash
#
# local-ci.sh — run the EXACT CI checks locally, in a pinned container,
# with zero toolchain pollution on the host. "Green here ⇒ green in CI".
#
#   ./scripts/local-ci.sh            # build image (cached) + run all checks
#   LOCAL_CI_OFFLINE=1 ./scripts/local-ci.sh   # also cut the network (warm/offline proof)
#
# Runs share one Gradle volume, so they are serialised: the host mode takes an
# exclusive flock before any container starts and a second run waits for its
# turn (LOCAL_CI_LOCK, LOCAL_CI_LOCK_WAIT; see scripts/lib/gradle-lock.sh).
# The container is named unraidcontrol-localci-<worktree directory name>.
#
# One file, two modes: on the host it builds the image and re-invokes
# itself inside the container; inside the container it runs Gradle.
#
set -euo pipefail

# ─────────────────────────────────────────────────────────────────────
# THE canonical CI task list. This is the single source of truth and must
# stay in lockstep with .github/workflows/ci.yml:
#   build-debug   → :app:assembleDirectDebug :app:lintDirectDebug
#   build-release → :app:assembleRelease     (both `direct` + `store`
#                   flavors per ADR-0040; debug-signed when no keystore
#                   is present — which is also exactly what CI does now:
#                   the release signature is added at the tag, ADR-0004)
# generateApolloSources is a transitive dependency of assemble; it is
# listed explicitly first so Apollo codegen failures surface crisply.
# If CI's task list changes, change ONLY this array.
# ─────────────────────────────────────────────────────────────────────
GRADLE_TASKS=(
  :app:generateApolloSources
  :app:lintDirectDebug
  :app:assembleDirectDebug
  :app:assembleRelease
)

IMAGE="unraidcontrol-localci:1"
VOLUME="unraidcontrol-gradle"   # named volume = Gradle user home (deps cache,
                                # wrapper dist, build cache). Survives between
                                # runs so only the first run downloads.

# ===== in-container mode: run the actual Gradle build ==================
if [[ "${IN_LOCAL_CI_CONTAINER:-}" == "1" ]]; then
  GRADLE_FLAGS=(--stacktrace --no-daemon --console=plain)
  if [[ "${LOCAL_CI_OFFLINE:-}" == "1" ]]; then
    GRADLE_FLAGS+=(--offline)
    echo ">> OFFLINE mode: --offline + no container network"
  fi
  # CI runs the unit tests (ADR-0036, `test` job). Include them whenever a
  # test source set exists, so this stays in lockstep.
  if [[ -d app/src/test ]]; then
    GRADLE_TASKS+=(:app:testDirectDebugUnitTest)
    echo ">> test sources detected → adding :app:testDirectDebugUnitTest"
  fi
  echo ">> ./gradlew ${GRADLE_TASKS[*]} ${GRADLE_FLAGS[*]}"
  exec ./gradlew "${GRADLE_TASKS[@]}" "${GRADLE_FLAGS[@]}"
fi

# ===== host mode: build the image, then run this script in it =========
command -v docker >/dev/null || { echo "ERROR: docker not found on PATH" >&2; exit 1; }

REPO="$(git rev-parse --show-toplevel)"
HOST_UID="$(id -u)"
HOST_GID="$(id -g)"

# shellcheck source=lib/gradle-lock.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/gradle-lock.sh"
gradle_lock_acquire "${REPO}"

echo "==> Building image ${IMAGE} (cached if unchanged)…"
gradle_lock_run docker build \
  --build-arg "HOST_UID=${HOST_UID}" \
  --build-arg "HOST_GID=${HOST_GID}" \
  -t "${IMAGE}" \
  -f "${REPO}/docker/Dockerfile" \
  "${REPO}"

DOCKER_RUN=(
  docker run --rm
  --name "${GRADLE_LOCK_CONTAINER}"
  -e IN_LOCAL_CI_CONTAINER=1
  -e "LOCAL_CI_OFFLINE=${LOCAL_CI_OFFLINE:-}"
  -v "${REPO}:/work"
  -v "${VOLUME}:/home/builder/.gradle"
  -w /work
)
if [[ "${LOCAL_CI_OFFLINE:-}" == "1" ]]; then
  DOCKER_RUN+=(--network none)
fi
DOCKER_RUN+=("${IMAGE}" bash scripts/local-ci.sh)

echo "==> Running CI checks in container…"
START=$(date +%s)
if gradle_lock_run "${DOCKER_RUN[@]}"; then
  echo "==> LOCAL CI PASSED in $(( $(date +%s) - START ))s — safe to push."
else
  rc=$?
  echo "==> LOCAL CI FAILED (rc=${rc}) in $(( $(date +%s) - START ))s — fix before pushing." >&2
  exit "${rc}"
fi
