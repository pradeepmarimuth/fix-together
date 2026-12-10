#!/usr/bin/env bash
set -euo pipefail
umask 077

project_dir="$(cd "$(dirname "$0")" && pwd)"
cd "$project_dir"
state_dir="${FIX_STATE_DIR:-$project_dir/.runtime}"
web_port="${FIX_WEB_PORT:-8080}"
db_port="${FIX_DB_PORT:-13306}"
[[ "$web_port" =~ ^[0-9]{1,5}$ && "$db_port" =~ ^[0-9]{1,5}$ ]] || {
    echo "FIX_WEB_PORT and FIX_DB_PORT must be numeric port numbers." >&2
    exit 1
}

for program in java mvn mysqld mysql nginx curl openssl; do
    command -v "$program" >/dev/null || { echo "Missing required command: $program" >&2; exit 1; }
done

mkdir -p "$state_dir"
state_dir="$(cd "$state_dir" && pwd)"
mkdir "$state_dir/run.lock" 2>/dev/null || {
    echo "A FixTogether launcher already holds $state_dir/run.lock." >&2
    exit 1
}
pids=()
cleanup() {
    set +u
    for (( index=${#pids[@]}-1; index>=0; index-- )); do
        kill "${pids[index]}" 2>/dev/null || true
    done
    for pid in "${pids[@]}"; do
        wait "$pid" 2>/dev/null || true
    done
    rmdir "$state_dir/run.lock"
}
trap cleanup EXIT
trap 'exit 0' INT TERM

mkdir -p "$state_dir/logs" "$state_dir/nginx/client_body" "$state_dir/nginx/proxy"
if [[ ! -s "$state_dir/secrets.env" ]]; then
    {
        printf 'jwt_key=%s\n' "$(openssl rand -hex 32)"
        for account in root identity repairs bookings; do
            printf '%s_password=%s\n' "$account" "$(openssl rand -hex 24)"
        done
    } > "$state_dir/secrets.env.tmp"
    mv "$state_dir/secrets.env.tmp" "$state_dir/secrets.env"
fi
source "$state_dir/secrets.env"
export FIX_JWT_KEY="$jwt_key" FIX_DB_PORT="$db_port"

echo "Building Spring Boot services..."
mvn -q -f "$project_dir/pom.xml" -Dmaven.repo.local="${FIX_MAVEN_REPO:-$state_dir/maven}" -DskipTests package

if [[ ! -d "$state_dir/mysql" ]]; then
    echo "Initializing FixTogether's private MySQL data directory..."
    mysql_init_dir="$(mktemp -d "$state_dir/mysql-init.XXXXXX")"
    mysqld --no-defaults --initialize-insecure --datadir="$mysql_init_dir" \
        >"$state_dir/logs/mysql-init.log" 2>&1 || {
        tail -30 "$state_dir/logs/mysql-init.log" >&2
        exit 1
    }
    mv "$mysql_init_dir" "$state_dir/mysql"
fi

cat > "$state_dir/mysql-init.sql" <<SQL
ALTER USER 'root'@'localhost' IDENTIFIED BY '$root_password';
CREATE DATABASE IF NOT EXISTS fix_identity CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS fix_repairs CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS fix_bookings CHARACTER SET utf8mb4;
CREATE USER IF NOT EXISTS 'identity'@'127.0.0.1' IDENTIFIED BY '$identity_password';
CREATE USER IF NOT EXISTS 'repairs'@'127.0.0.1' IDENTIFIED BY '$repairs_password';
CREATE USER IF NOT EXISTS 'bookings'@'127.0.0.1' IDENTIFIED BY '$bookings_password';
GRANT ALL PRIVILEGES ON fix_identity.* TO 'identity'@'127.0.0.1';
GRANT ALL PRIVILEGES ON fix_repairs.* TO 'repairs'@'127.0.0.1';
GRANT ALL PRIVILEGES ON fix_bookings.* TO 'bookings'@'127.0.0.1';
SQL
cat > "$state_dir/mysql-client.cnf" <<CONF
[client]
host=127.0.0.1
port=$db_port
user=identity
password=$identity_password
database=fix_identity
CONF

await_ready() {
    local name="$1" pid="$2" log="$3"
    shift 3
    for (( attempt=0; attempt<60; attempt++ )); do
        if ! kill -0 "$pid" 2>/dev/null; then break; fi
        if "$@" >/dev/null 2>&1; then return 0; fi
        sleep 1
    done
    echo "$name did not start. See $log" >&2
    tail -30 "$log" >&2
    return 1
}

# Use a short Unix socket path even when the project is nested deeply.
socket_dir="$(mktemp -d "${TMPDIR:-/tmp}/ft.XXXXXX")"
trap 'cleanup; rm -f "$socket_dir/mysql.sock" "$socket_dir/mysql.sock.lock"; rmdir "$socket_dir" 2>/dev/null || true' EXIT

echo "Starting MySQL, identity, repairs, bookings, and NGINX..."
mysqld --no-defaults --datadir="$state_dir/mysql" --bind-address=127.0.0.1 --port="$db_port" \
    --socket="$socket_dir/mysql.sock" --pid-file="$state_dir/mysql.pid" --mysqlx=OFF \
    --skip-name-resolve --init-file="$state_dir/mysql-init.sql" >"$state_dir/logs/mysql.log" 2>&1 &
mysql_pid=$!
pids+=("$mysql_pid")
await_ready MySQL "$mysql_pid" "$state_dir/logs/mysql.log" \
    mysql --defaults-extra-file="$state_dir/mysql-client.cnf" --connect-timeout=1 -e 'SELECT 1'

for service in identity repairs bookings; do
    credential="${service}_password"
    FIX_DB_PASSWORD="${!credential}" java -jar "$project_dir/$service/target/$service.jar" \
        >"$state_dir/logs/$service.log" 2>&1 &
    pids+=("$!")
done

services=(identity repairs bookings)
ports=(18081 18082 18083)
for index in 0 1 2; do
    service="${services[index]}"
    await_ready "$service" "${pids[index+1]}" "$state_dir/logs/$service.log" \
        curl -fsS --max-time 2 "http://127.0.0.1:${ports[index]}/health"
done

cat > "$state_dir/nginx.conf" <<CONF
worker_processes 1;
pid "$state_dir/nginx.pid";
error_log stderr warn;
events { worker_connections 256; }
http {
    types {
        text/html html;
        text/css css;
        text/javascript js;
        image/svg+xml svg;
    }
    default_type application/octet-stream;
    access_log off;
    client_body_temp_path "$state_dir/nginx/client_body";
    proxy_temp_path "$state_dir/nginx/proxy";
    fastcgi_temp_path "$state_dir/nginx";
    uwsgi_temp_path "$state_dir/nginx";
    scgi_temp_path "$state_dir/nginx";
    server {
        listen 127.0.0.1:$web_port;
        root "$project_dir/web";
        index index.html;
        client_max_body_size 32k;
        add_header X-Content-Type-Options nosniff always;
        add_header Content-Security-Policy "default-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'" always;
        location / { try_files \$uri \$uri/ =404; }
        location /api/auth/ { proxy_pass http://127.0.0.1:18081; }
        location /api/repairs { proxy_pass http://127.0.0.1:18082; }
        location /api/bookings { proxy_pass http://127.0.0.1:18083; }
    }
}
CONF

nginx -p "$state_dir/" -c "$state_dir/nginx.conf" -g 'daemon off;' >"$state_dir/logs/nginx.log" 2>&1 &
nginx_pid=$!
pids+=("$nginx_pid")
await_ready NGINX "$nginx_pid" "$state_dir/logs/nginx.log" \
    curl -fsS --max-time 2 "http://127.0.0.1:$web_port/"
echo "FixTogether is ready at http://127.0.0.1:$web_port — press Ctrl+C to stop."

while true; do
    for pid in "${pids[@]}"; do
        if ! kill -0 "$pid" 2>/dev/null; then
            echo "A service stopped. See $state_dir/logs for details." >&2
            exit 1
        fi
    done
    sleep 2
done
