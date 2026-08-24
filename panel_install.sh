#!/usr/bin/env bash
set -Eeuo pipefail

REPO="emma2024805/flux-panel-custom"
VERSION="v1.4.3-stable.1"
APP_DIR="${FLUX_PANEL_DIR:-/opt/flux-panel-custom}"
RELEASE_BASE="https://github.com/${REPO}/releases/download/${VERSION}"
BUNDLE_NAME="flux-panel-custom-${VERSION}.tar.gz"

if [[ ${EUID} -eq 0 ]]; then SUDO=""; else SUDO="sudo"; fi
log() { printf '\n[%s] %s\n' "$(date '+%H:%M:%S')" "$*"; }
fail() { printf '\n错误：%s\n' "$*" >&2; exit 1; }
need_command() { command -v "$1" >/dev/null 2>&1; }

install_base_tools() {
  if need_command curl && need_command tar && need_command openssl; then return; fi
  if need_command apt-get; then
    $SUDO apt-get update
    $SUDO apt-get install -y curl ca-certificates tar openssl
  elif need_command dnf; then
    $SUDO dnf install -y curl ca-certificates tar openssl
  elif need_command yum; then
    $SUDO yum install -y curl ca-certificates tar openssl
  else
    fail "当前系统缺少 curl、tar 或 openssl"
  fi
}

install_docker() {
  if need_command docker; then return; fi
  log "未检测到 Docker，开始自动安装"
  local installer
  installer="$(mktemp)"
  curl -fsSL https://get.docker.com -o "$installer"
  $SUDO sh "$installer"
  rm -f "$installer"
  if need_command systemctl; then $SUDO systemctl enable --now docker; fi
}

detect_compose() {
  if docker compose version >/dev/null 2>&1; then COMPOSE=(docker compose)
  elif need_command docker-compose; then COMPOSE=(docker-compose)
  else fail "Docker 已安装，但缺少 Docker Compose"; fi
}

load_env() {
  if [[ -f "${APP_DIR}/.env" ]]; then
    set -a
    # shellcheck disable=SC1091
    source "${APP_DIR}/.env"
    set +a
  fi
}

create_env() {
  [[ -f "${APP_DIR}/.env" ]] && return
  local db_name db_user db_password jwt_secret
  db_name="flux_$(openssl rand -hex 6)"
  db_user="flux_$(openssl rand -hex 6)"
  db_password="$(openssl rand -hex 20)"
  jwt_secret="$(openssl rand -hex 32)"
  cat > "${APP_DIR}/.env" <<EOF
COMPOSE_PROJECT_NAME=flux-panel-custom
DB_NAME=${db_name}
DB_USER=${db_user}
DB_PASSWORD=${db_password}
JWT_SECRET=${jwt_secret}
FRONTEND_PORT=${FRONTEND_PORT:-7366}
BACKEND_PORT=${BACKEND_PORT:-7365}
EOF
  chmod 600 "${APP_DIR}/.env"
}

configure_panel_address() {
  load_env
  local panel_host panel_addr now
  panel_host="${PANEL_PUBLIC_HOST:-}"
  if [[ -z "$panel_host" ]]; then
    panel_host="$(curl -4fsS --max-time 8 https://api.ipify.org 2>/dev/null || true)"
  fi
  [[ -n "$panel_host" ]] || return 0
  panel_addr="${panel_host}:${BACKEND_PORT}"
  now="$(date +%s%3N)"
  docker exec flux-custom-mysql mysql -u root -p"${DB_PASSWORD}" "${DB_NAME}" \
    -e "INSERT INTO vite_config (name,value,time) SELECT 'ip','${panel_addr}',${now} WHERE NOT EXISTS (SELECT 1 FROM vite_config WHERE name='ip'); UPDATE vite_config SET value='${panel_addr}',time=${now} WHERE name='ip';"
}

backup_panel() {
  [[ -f "${APP_DIR}/.env" ]] || return 0
  load_env
  local backup_dir stamp
  stamp="$(date '+%Y%m%d-%H%M%S')"
  backup_dir="${APP_DIR}/backups/${stamp}"
  mkdir -p "$backup_dir"
  cp "${APP_DIR}/.env" "${backup_dir}/.env"
  if docker ps --format '{{.Names}}' | grep -qx 'flux-custom-mysql'; then
    docker exec flux-custom-mysql mysqldump -u root -p"${DB_PASSWORD}" \
      --single-transaction --routines --triggers "${DB_NAME}" > "${backup_dir}/database.sql"
  fi
  printf '备份目录：%s\n' "$backup_dir"
}

download_release() {
  local temp_dir bundle checksum expected actual
  temp_dir="$(mktemp -d)"
  bundle="${temp_dir}/${BUNDLE_NAME}"
  checksum="${bundle}.sha256"
  log "下载自定义面板 ${VERSION}"
  curl -fL --connect-timeout 15 --max-time 600 --retry 3 "${RELEASE_BASE}/${BUNDLE_NAME}" -o "$bundle" || \
    curl -fL --connect-timeout 15 --max-time 600 --retry 3 "https://ghfast.top/${RELEASE_BASE}/${BUNDLE_NAME}" -o "$bundle" || \
    fail "无法下载发布包 ${VERSION}，请检查服务器到 GitHub 的网络"
  curl -fL --connect-timeout 15 --max-time 120 --retry 3 "${RELEASE_BASE}/${BUNDLE_NAME}.sha256" -o "$checksum" || \
    curl -fL --connect-timeout 15 --max-time 120 --retry 3 "https://ghfast.top/${RELEASE_BASE}/${BUNDLE_NAME}.sha256" -o "$checksum" || \
    fail "无法下载发布包校验文件"
  expected="$(awk '{print $1}' "$checksum")"
  actual="$(sha256sum "$bundle" | awk '{print $1}')"
  [[ -n "$expected" && "$expected" == "$actual" ]] || fail "安装包校验失败"
  mkdir -p "$APP_DIR"
  if [[ -f "${APP_DIR}/docker-compose-release.yml" ]]; then backup_panel; fi
  find "$APP_DIR" -mindepth 1 -maxdepth 1 ! -name '.env' ! -name 'backups' -exec rm -rf -- {} +
  tar -xzf "$bundle" -C "$APP_DIR" --strip-components=1
  rm -rf "$temp_dir"
}

wait_mysql() {
  log "等待数据库就绪"
  local state
  for _ in $(seq 1 60); do
    state="$(docker inspect -f '{{.State.Health.Status}}' flux-custom-mysql 2>/dev/null || true)"
    [[ "$state" == "healthy" ]] && return 0
    sleep 2
  done
  fail "数据库启动超时，请运行：cd ${APP_DIR} && ${COMPOSE[*]} -f docker-compose-release.yml logs mysql"
}

apply_migrations() {
  load_env
  local migration
  for migration in "${APP_DIR}"/database/migrations/*.sql; do
    [[ -f "$migration" ]] || continue
    log "应用数据库迁移：$(basename "$migration")"
    docker exec -i flux-custom-mysql mysql -u root -p"${DB_PASSWORD}" "${DB_NAME}" < "$migration"
  done
}

start_panel() {
  cd "$APP_DIR"
  load_env
  "${COMPOSE[@]}" -f docker-compose-release.yml up -d mysql
  wait_mysql
  apply_migrations
  configure_panel_address
  "${COMPOSE[@]}" -f docker-compose-release.yml up -d
  for _ in $(seq 1 60); do
    if docker ps --format '{{.Names}}' | grep -qx 'flux-custom-frontend'; then
      printf '\n安装完成。\n面板地址：http://服务器IP:%s\n后端/节点端口：%s\n默认账号：admin_user\n默认密码：admin_user（登录后立即修改）\n安装目录：%s\n' "${FRONTEND_PORT}" "${BACKEND_PORT}" "$APP_DIR"
      return 0
    fi
    sleep 2
  done
  "${COMPOSE[@]}" -f docker-compose-release.yml ps
  fail "面板未正常启动，请查看容器日志"
}

install_or_update() {
  install_base_tools
  install_docker
  detect_compose
  download_release
  create_env
  start_panel
}

show_status() {
  install_base_tools; install_docker; detect_compose
  [[ -d "$APP_DIR" ]] || fail "面板尚未安装"
  cd "$APP_DIR"
  "${COMPOSE[@]}" -f docker-compose-release.yml ps
}

uninstall_panel() {
  [[ "${2:-}" == "--yes" ]] || fail "确认后执行：$0 uninstall --yes"
  install_base_tools; install_docker; detect_compose
  [[ -d "$APP_DIR" ]] || fail "面板尚未安装"
  backup_panel
  cd "$APP_DIR"
  "${COMPOSE[@]}" -f docker-compose-release.yml down --volumes --remove-orphans
  printf '已卸载，备份保留在：%s/backups\n' "$APP_DIR"
}

case "${1:-install}" in
  install|update) install_or_update ;;
  backup) install_base_tools; install_docker; backup_panel ;;
  status) show_status ;;
  uninstall) uninstall_panel "$@" ;;
  *) fail "用法：$0 [install|update|backup|status|uninstall --yes]" ;;
esac
