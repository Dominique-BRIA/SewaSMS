#!/usr/bin/env bash
# Prépare une machine Ubuntu 24.04 pour le serveur SewaSMS : PostgreSQL, Java, Caddy, compte, base, service, sauvegarde.
# Usage : sudo bash preparer.sh [nom.de.domaine]
# Rejouable. Ne redémarre ni la machine, ni les services des autres projets.
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "À lancer avec sudo."; exit 1; }
domaine="${1:-}"
export DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=l NEEDRESTART_SUSPEND=1

etape() { printf '\n== %s\n' "$*"; }

etape "Paquets"
caddy_absent=$(command -v caddy >/dev/null && echo non || echo oui)
apt-get update -q
apt-get install -yq --no-install-recommends postgresql openjdk-21-jre-headless caddy
# Caddy démarre avec une page d'accueil : on l'arrête tant qu'aucun domaine n'est réglé.
[ "$caddy_absent" = oui ] && [ -z "$domaine" ] && systemctl disable --now caddy

etape "PostgreSQL, réglé pour une petite machine"
version=$(ls /etc/postgresql | sort -n | tail -1)
conf=/etc/postgresql/$version/main/conf.d/sewasms.conf
nouveau=$(mktemp)
cat > "$nouveau" <<'FIN'
listen_addresses = '127.0.0.1'
max_connections = 20
shared_buffers = 48MB
work_mem = 2MB
maintenance_work_mem = 32MB
effective_cache_size = 200MB
FIN
if ! cmp -s "$nouveau" "$conf"; then
    install -m 644 "$nouveau" "$conf"
    systemctl restart "postgresql@$version-main"
fi
rm -f "$nouveau"

etape "Compte et dossiers"
id sewasms >/dev/null 2>&1 || useradd --system --home-dir /opt/sewasms --shell /usr/sbin/nologin sewasms
install -d -m 755 /opt/sewasms
install -d -m 750 -o root -g sewasms /etc/sewasms
install -d -m 700 -o postgres -g postgres /var/backups/sewasms

etape "Base et secrets"
env=/etc/sewasms/sewasms.env
if [ ! -f "$env" ]; then
    mdp=$(openssl rand -hex 24)
    install -m 640 -o root -g sewasms /dev/null "$env"
    cat > "$env" <<FIN
SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5432/sewasms
SPRING_DATASOURCE_USERNAME=sewasms
SPRING_DATASOURCE_PASSWORD=$mdp
SEWASMS_SECRET_NUMEROS=$(openssl rand -hex 32)
FIN
fi
# La clé du serveur : si elle est perdue, toutes les attestations déjà reçues par les téléphones le sont aussi.
grep -q '^SEWASMS_CLE_SERVEUR=' "$env" || echo "SEWASMS_CLE_SERVEUR=$(openssl rand -hex 32)" >> "$env"
# Facultatif : le compte de service Firebase, pour réveiller les téléphones endormis.
if [ -f /etc/sewasms/firebase.json ]; then
    chown root:sewasms /etc/sewasms/firebase.json && chmod 640 /etc/sewasms/firebase.json
    grep -q '^SEWASMS_FIREBASE=' "$env" || echo "SEWASMS_FIREBASE=/etc/sewasms/firebase.json" >> "$env"
fi
mdp=$(sed -n 's/^SPRING_DATASOURCE_PASSWORD=//p' "$env")
cd /
if [ "$(sudo -u postgres psql -Atc "select 1 from pg_roles where rolname='sewasms'")" != 1 ]; then
    sudo -u postgres psql -qv ON_ERROR_STOP=1 <<< "create role sewasms login password '$mdp'"
fi
if [ "$(sudo -u postgres psql -Atc "select 1 from pg_database where datname='sewasms'")" != 1 ]; then
    sudo -u postgres createdb -O sewasms -E UTF8 -T template0 sewasms
fi

etape "Service"
cat > /etc/systemd/system/sewasms.service <<'FIN'
[Unit]
Description=Serveur SewaSMS
After=network-online.target postgresql.service
Wants=network-online.target
ConditionPathExists=/opt/sewasms/serveur.jar

[Service]
User=sewasms
EnvironmentFile=/etc/sewasms/sewasms.env
ExecStart=/usr/bin/java -Xms32m -Xmx160m -Xss512k -XX:+UseSerialGC -XX:MaxMetaspaceSize=128m -XX:ReservedCodeCacheSize=48m -XX:TieredStopAtLevel=1 -jar /opt/sewasms/serveur.jar
Restart=on-failure
RestartSec=10
SuccessExitStatus=143
MemoryMax=420M
NoNewPrivileges=true
ProtectSystem=strict
ProtectHome=true
PrivateTmp=true
PrivateDevices=true
ProtectKernelTunables=true
ProtectKernelModules=true
ProtectControlGroups=true
RestrictSUIDSGID=true
RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX
InaccessiblePaths=-/srv/bria

[Install]
WantedBy=multi-user.target
FIN
systemctl daemon-reload

etape "Sauvegarde chaque nuit, sept jours gardés"
cat > /etc/cron.d/sewasms <<'FIN'
SHELL=/bin/bash
20 2 * * * postgres set -o pipefail; cd /var/backups/sewasms && pg_dump -Fc sewasms > en-cours && mv en-cours sewasms-$(date +\%u).dump
FIN
chmod 644 /etc/cron.d/sewasms

if [ -n "$domaine" ]; then
    etape "HTTPS pour $domaine"
    cat > /etc/caddy/Caddyfile <<FIN
$domaine {
    encode gzip
    request_body {
        max_size 256KB
    }
    handle /v1/* {
        reverse_proxy 127.0.0.1:8090
    }
    # Fermée par le serveur, sauf si SEWASMS_GESTION_PUBLIQUE donne le nom du site.
    @gestion path /gestion /gestion/*
    handle @gestion {
        reverse_proxy 127.0.0.1:8090
    }
    handle {
        respond 404
    }
}
FIN
    caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
    systemctl enable caddy
    systemctl restart caddy
fi

etape "État"
systemctl is-active "postgresql@$version-main" | sed 's/^/PostgreSQL : /'
java -version 2>&1 | head -1
PGPASSWORD=$mdp psql -h 127.0.0.1 -U sewasms sewasms -Atc "select 'Base joignable, PostgreSQL ' || current_setting('server_version')"
free -m | sed -n 2p
