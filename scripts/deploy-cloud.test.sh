#!/bin/sh

set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
DEPLOY_SCRIPT="$SCRIPT_DIR/deploy-cloud.sh"
COMPOSE_FILE="$SCRIPT_DIR/../docker-compose.cloud.yml"
TEST_DIR=$(mktemp -d "${TMPDIR:-/tmp}/apex-cloud-deploy-test.XXXXXX")

cleanup() {
    rm -rf "$TEST_DIR"
}

fail() {
    echo "FAIL: $1" >&2
    exit 1
}

trap cleanup EXIT INT TERM

test -f "$COMPOSE_FILE" || fail "cloud compose file is missing"
grep -q 'container_name: apex-mysql' "$COMPOSE_FILE" || fail "cloud compose does not run MySQL"
if grep -q 'external: true' "$COMPOSE_FILE"; then
    fail "cloud compose must not attach an external MySQL network"
fi
if grep -q '"3306:3306"' "$COMPOSE_FILE"; then
    fail "cloud compose must not publish MySQL"
fi
if grep -q '"6379:6379"' "$COMPOSE_FILE"; then
    fail "cloud compose must not publish Redis"
fi
grep -q 'APEX_HTTP_BIND' "$COMPOSE_FILE" || fail "cloud compose does not bind only the frontend port"

sh "$DEPLOY_SCRIPT" --help | grep -q -- '--be' || fail "backend option is missing from help"
sh "$DEPLOY_SCRIPT" --help | grep -q -- '--fe' || fail "frontend option is missing from help"
sh "$DEPLOY_SCRIPT" --help | grep -q -- '--install-command' || fail "global command installer is missing from help"

GLOBAL_BIN="$TEST_DIR/global-bin"
GLOBAL_COMMAND="$GLOBAL_BIN/deploy-cloud.sh"
mkdir -p "$GLOBAL_BIN"
APEX_COMMAND_PATH="$GLOBAL_COMMAND" sh "$DEPLOY_SCRIPT" --install-command \
    >"$TEST_DIR/install-command.log" 2>&1 \
    || fail "global command installation failed"
test -x "$GLOBAL_COMMAND" || fail "global command is not executable"
grep -q "$SCRIPT_DIR/deploy-cloud.sh" "$GLOBAL_COMMAND" || fail "global command does not use the repository script"
APEX_COMMAND_PATH="$GLOBAL_COMMAND" sh "$DEPLOY_SCRIPT" --install-command \
    >"$TEST_DIR/reinstall-command.log" 2>&1 \
    || fail "global command cannot be updated idempotently"

FOREIGN_COMMAND="$GLOBAL_BIN/foreign-command"
echo '# foreign command' >"$FOREIGN_COMMAND"
if APEX_COMMAND_PATH="$FOREIGN_COMMAND" sh "$DEPLOY_SCRIPT" --install-command \
    >"$TEST_DIR/foreign-command.log" 2>&1; then
    fail "global command installer overwrote an unrelated command"
fi
grep -q '^# foreign command$' "$FOREIGN_COMMAND" || fail "unrelated command content was changed"

(
    cd "$TEST_DIR"
    PATH="$GLOBAL_BIN:$PATH" deploy-cloud.sh --help | grep -q -- '--be'
) || fail "global command cannot run outside the repository"

GIT_MOCK_BIN="$TEST_DIR/git-bin"
GIT_PULL_MARKER="$TEST_DIR/git-pull.marker"
mkdir -p "$GIT_MOCK_BIN"
cat >"$GIT_MOCK_BIN/git" <<'EOF'
#!/bin/sh
touch "$GIT_PULL_MARKER"
exit 0
EOF
chmod +x "$GIT_MOCK_BIN/git"

DEFAULT_ENV="$TEST_DIR/default.env"
if PATH="$GIT_MOCK_BIN:$PATH" GIT_PULL_MARKER="$GIT_PULL_MARKER" \
    APEX_ENV_FILE="$DEFAULT_ENV" sh "$DEPLOY_SCRIPT" >"$TEST_DIR/default.log" 2>&1; then
    fail "default deployment should stop when production environment is missing"
fi
test -f "$GIT_PULL_MARKER" || fail "default deployment did not pull the latest code"

FIRST_ENV="$TEST_DIR/first.env"
if APEX_ENV_FILE="$FIRST_ENV" sh "$DEPLOY_SCRIPT" --check >"$TEST_DIR/first.log" 2>&1; then
    fail "missing production environment should be rejected"
fi
test ! -e "$FIRST_ENV" || fail "deployment script must not create the environment file"
grep -q '未找到生产配置' "$TEST_DIR/first.log" || fail "missing environment error is not actionable"

cp "$SCRIPT_DIR/../.env.cloud.example" "$FIRST_ENV"
if APEX_ENV_FILE="$FIRST_ENV" sh "$DEPLOY_SCRIPT" --check >"$TEST_DIR/placeholder.log" 2>&1; then
    fail "placeholder secrets should be rejected"
fi
grep -q 'change_me' "$TEST_DIR/placeholder.log" || fail "placeholder error is not actionable"

MOCK_BIN="$TEST_DIR/bin"
mkdir -p "$MOCK_BIN"
cat >"$MOCK_BIN/docker" <<'EOF'
#!/bin/sh
if [ -n "${DOCKER_CALL_LOG:-}" ]; then
    echo "$*" >>"$DOCKER_CALL_LOG"
fi
case "$1" in
    info|network)
        exit 0
        ;;
    compose)
        case "$*" in
            *" ps -q backend")
                echo backend-id
                ;;
            *" ps -q frontend")
                echo frontend-id
                ;;
        esac
        exit 0
        ;;
    inspect)
        case "$*" in
            *backend-id)
                echo healthy
                ;;
            *frontend-id)
                echo running
                ;;
        esac
        exit 0
        ;;
esac
exit 1
EOF
chmod +x "$MOCK_BIN/docker"

cat >"$MOCK_BIN/git" <<'EOF'
#!/bin/sh
exit 0
EOF
chmod +x "$MOCK_BIN/git"

cat >"$MOCK_BIN/curl" <<'EOF'
#!/bin/sh
echo "$*" >>"$CURL_CALL_LOG"
exit 0
EOF
chmod +x "$MOCK_BIN/curl"

VALID_ENV="$TEST_DIR/valid.env"
cat >"$VALID_ENV" <<'EOF'
APEX_HTTP_BIND=0.0.0.0
APEX_HTTP_PORT=8088
MYSQL_HOST=mysql
MYSQL_PORT=3306
MYSQL_DATABASE=apex
MYSQL_ROOT_PASSWORD=test-root-password
MYSQL_USER=apex_app
MYSQL_PASSWORD=test-password
REDIS_PASSWORD=test-redis-password
APEX_JWT_SECRET=0123456789abcdef0123456789abcdef
EOF

PATH="$MOCK_BIN:$PATH" APEX_ENV_FILE="$VALID_ENV" \
    sh "$DEPLOY_SCRIPT" --check >"$TEST_DIR/check.log" 2>&1 \
    || fail "valid prerequisite check failed"
grep -q '检查通过' "$TEST_DIR/check.log" || fail "successful check was not reported"

EXTERNAL_ENV="$TEST_DIR/external-mysql.env"
sed 's/^MYSQL_HOST=mysql$/MYSQL_HOST=127.0.0.1/' "$VALID_ENV" >"$EXTERNAL_ENV"
if PATH="$MOCK_BIN:$PATH" APEX_ENV_FILE="$EXTERNAL_ENV" \
    sh "$DEPLOY_SCRIPT" --check >"$TEST_DIR/external-mysql.log" 2>&1; then
    fail "external MySQL host should be rejected"
fi
grep -q 'MYSQL_HOST 必须为 mysql' "$TEST_DIR/external-mysql.log" || fail "external MySQL error is not actionable"

MISSING_ROOT_ENV="$TEST_DIR/missing-root.env"
grep -v '^MYSQL_ROOT_PASSWORD=' "$VALID_ENV" >"$MISSING_ROOT_ENV"
if PATH="$MOCK_BIN:$PATH" APEX_ENV_FILE="$MISSING_ROOT_ENV" \
    sh "$DEPLOY_SCRIPT" --check >"$TEST_DIR/missing-root.log" 2>&1; then
    fail "missing MySQL root password should be rejected"
fi
grep -q '缺少 MYSQL_ROOT_PASSWORD' "$TEST_DIR/missing-root.log" || fail "missing root password error is not actionable"

BACKEND_DOCKER_LOG="$TEST_DIR/backend-docker.log"
BACKEND_CURL_LOG="$TEST_DIR/backend-curl.log"
PATH="$MOCK_BIN:$PATH" APEX_ENV_FILE="$VALID_ENV" \
    DOCKER_CALL_LOG="$BACKEND_DOCKER_LOG" CURL_CALL_LOG="$BACKEND_CURL_LOG" \
    sh "$DEPLOY_SCRIPT" --be >"$TEST_DIR/backend.log" 2>&1 \
    || fail "backend-only deployment failed"
grep -q 'up -d mysql redis$' "$BACKEND_DOCKER_LOG" || fail "backend-only deployment did not start MySQL and Redis"
grep -q 'up -d --build --no-deps backend$' "$BACKEND_DOCKER_LOG" || fail "backend-only deployment selected wrong services"
if grep -q ' network ' "$BACKEND_DOCKER_LOG"; then
    fail "cloud deployment inspected an external Docker network"
fi
test ! -s "$BACKEND_CURL_LOG" || fail "backend-only deployment should rely on container health"

FRONTEND_DOCKER_LOG="$TEST_DIR/frontend-docker.log"
FRONTEND_CURL_LOG="$TEST_DIR/frontend-curl.log"
PATH="$MOCK_BIN:$PATH" APEX_ENV_FILE="$VALID_ENV" \
    DOCKER_CALL_LOG="$FRONTEND_DOCKER_LOG" CURL_CALL_LOG="$FRONTEND_CURL_LOG" \
    sh "$DEPLOY_SCRIPT" --fe >"$TEST_DIR/frontend.log" 2>&1 \
    || fail "frontend-only deployment failed"
grep -q 'up -d --build --no-deps frontend$' "$FRONTEND_DOCKER_LOG" || fail "frontend-only deployment selected wrong services"
grep -q 'http://127.0.0.1:8088/$' "$FRONTEND_CURL_LOG" || fail "frontend-only deployment did not verify the homepage"

INFRA_COMPOSE="$SCRIPT_DIR/../docker-compose.infra.yml"
test -f "$INFRA_COMPOSE" || fail "infra compose file is missing"
if grep -q 'container_name: apex-mysql' "$INFRA_COMPOSE"; then
    fail "infra compose must reuse the shared MySQL"
fi
if grep -q 'ports:' "$INFRA_COMPOSE"; then
    fail "infra compose must not publish host ports"
fi

INFRA_ENV="$TEST_DIR/infra.env"
grep -v '^MYSQL_ROOT_PASSWORD=' "$VALID_ENV" >"$INFRA_ENV"
echo 'APEX_STACK=infra' >>"$INFRA_ENV"
INFRA_DOCKER_LOG="$TEST_DIR/infra-docker.log"
INFRA_CURL_LOG="$TEST_DIR/infra-curl.log"
PATH="$MOCK_BIN:$PATH" APEX_ENV_FILE="$INFRA_ENV" \
    DOCKER_CALL_LOG="$INFRA_DOCKER_LOG" CURL_CALL_LOG="$INFRA_CURL_LOG" \
    sh "$DEPLOY_SCRIPT" >"$TEST_DIR/infra.log" 2>&1 \
    || fail "infra deployment failed"
grep -q 'network inspect infra_shared$' "$INFRA_DOCKER_LOG" || fail "infra deployment did not check the shared network"
grep -q 'docker-compose.infra.yml up -d --build$' "$INFRA_DOCKER_LOG" || fail "infra deployment used the wrong compose file"
grep -q 'exec -T frontend wget -q -O /dev/null http://127.0.0.1/apex/api/health$' "$INFRA_DOCKER_LOG" \
    || fail "infra deployment did not verify the API through the frontend"
test ! -s "$INFRA_CURL_LOG" || fail "infra deployment should not probe a host port"

INFRA_BE_LOG="$TEST_DIR/infra-be-docker.log"
PATH="$MOCK_BIN:$PATH" APEX_ENV_FILE="$INFRA_ENV" \
    DOCKER_CALL_LOG="$INFRA_BE_LOG" CURL_CALL_LOG="$INFRA_CURL_LOG" \
    sh "$DEPLOY_SCRIPT" --be >"$TEST_DIR/infra-be.log" 2>&1 \
    || fail "infra backend-only deployment failed"
if grep -q 'up -d mysql redis' "$INFRA_BE_LOG"; then
    fail "infra backend-only deployment must not start bundled MySQL or Redis"
fi

ROOT_LAYOUT="$TEST_DIR/root-layout"
mkdir -p "$ROOT_LAYOUT"
cp "$DEPLOY_SCRIPT" "$ROOT_LAYOUT/deploy-cloud.sh"
cp "$COMPOSE_FILE" "$ROOT_LAYOUT/docker-compose.cloud.yml"
PATH="$MOCK_BIN:$PATH" APEX_ENV_FILE="$VALID_ENV" \
    sh "$ROOT_LAYOUT/deploy-cloud.sh" --check >"$TEST_DIR/root-layout.log" 2>&1 \
    || fail "deployment script failed from the project root"
grep -q '检查通过' "$TEST_DIR/root-layout.log" || fail "project-root execution was not reported"

echo "PASS: deploy-cloud.sh"
