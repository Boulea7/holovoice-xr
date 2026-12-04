#!/usr/bin/env bash
#
# install-launchagent.sh - T26: user-level LaunchAgent supervision for the
# HoloVoice XR Go daemon (engine/cmd/holovoice-daemon).
#
# Usage:
#   scripts/install-launchagent.sh install [--force]   build (if needed), render, load, start
#   scripts/install-launchagent.sh uninstall           boot out and remove the installed plist
#   scripts/install-launchagent.sh status              show launchd state and /api/v1/health
#   scripts/install-launchagent.sh render <out.plist>  render the template only (no launchctl)
#
# Overrides (environment):
#   HOLOVOICE_LABEL       LaunchAgent label            (default dev.holovoice.daemon)
#   HOLOVOICE_DAEMON_BIN  daemon binary path            (default <repo>/engine/holovoice-daemon)
#   HOLOVOICE_LISTEN      listen address                (default :9488)
#   HOLOVOICE_PROVIDER    ASR provider flag             (default local)
#   HOLOVOICE_AUTH_MODE   auth mode                     (default lan)
#   HOLOVOICE_DATA_DIR    data/DB directory             (default ~/.local/share/holovoice)
#   HOLOVOICE_LOG_DIR     log directory                (default ~/Library/Logs/HoloVoice)
#   HOLOVOICE_EXTRA_ARGS  extra daemon flags, word-split (e.g. "--no-mdns --ndjson")
#   HOLOVOICE_SKIP_PORT_CHECK=1  do not abort when the listen port is already busy
#
# The script never touches a running manual daemon unless its port check is
# bypassed; it only manages the label/plist it installed. The Python ASR worker
# (engine/local_asr/worker.py, 127.0.0.1:9489/9490) is a separate dependency and
# is not supervised here.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
TEMPLATE="$REPO_ROOT/deploy/holovoice-daemon.plist"

LABEL="${HOLOVOICE_LABEL:-dev.holovoice.daemon}"
DAEMON_BIN="${HOLOVOICE_DAEMON_BIN:-$REPO_ROOT/engine/holovoice-daemon}"
LISTEN="${HOLOVOICE_LISTEN:-:9488}"
PROVIDER="${HOLOVOICE_PROVIDER:-local}"
AUTH_MODE="${HOLOVOICE_AUTH_MODE:-lan}"
DATA_DIR="${HOLOVOICE_DATA_DIR:-$HOME/.local/share/holovoice}"
LOG_DIR="${HOLOVOICE_LOG_DIR:-$HOME/Library/Logs/HoloVoice}"
DB_PATH="$DATA_DIR/holovoice.db"
EXTRA_ARGS="${HOLOVOICE_EXTRA_ARGS:-}"
UID_NUM="$(id -u)"
PLIST_DST="$HOME/Library/LaunchAgents/$LABEL.plist"

log() { printf '%s\n' "[install-launchagent] $*"; }
die() { printf '%s\n' "[install-launchagent] ERROR: $*" >&2; exit 1; }

xml_escape() {
    # Escape the five XML predefined entities for text/attribute values.
    local s="$1"
    s="${s//&/&amp;}"
    s="${s//</&lt;}"
    s="${s//>/&gt;}"
    s="${s//\"/&quot;}"
    s="${s//\'/&apos;}"
    printf '%s' "$s"
}

# sed replacement escaping for the replacement side (delimiter is |).
sed_repl_escape() {
    local s="$1"
    s="${s//\\/\\\\}"
    s="${s//&/\\&}"
    s="${s//|/\\|}"
    printf '%s' "$s"
}

render_plist() {
    local out="$1"
    [[ -f "$TEMPLATE" ]] || die "template not found: $TEMPLATE"
    mkdir -p "$LOG_DIR" "$DATA_DIR"
    local tmp frag
    tmp="$(mktemp "${TMPDIR:-/tmp}/holovoice-plist.XXXXXX")"
    frag="$(mktemp "${TMPDIR:-/tmp}/holovoice-args.XXXXXX")"

    sed -e "s|@HOLOVOICE_LABEL@|$(sed_repl_escape "$LABEL")|g" \
        -e "s|@HOLOVOICE_DAEMON_BIN@|$(sed_repl_escape "$DAEMON_BIN")|g" \
        -e "s|@HOLOVOICE_LISTEN@|$(sed_repl_escape "$LISTEN")|g" \
        -e "s|@HOLOVOICE_PROVIDER@|$(sed_repl_escape "$PROVIDER")|g" \
        -e "s|@HOLOVOICE_AUTH_MODE@|$(sed_repl_escape "$AUTH_MODE")|g" \
        -e "s|@HOLOVOICE_DB@|$(sed_repl_escape "$DB_PATH")|g" \
        -e "s|@HOLOVOICE_LOG_DIR@|$(sed_repl_escape "$LOG_DIR")|g" \
        -e "s|@HOLOVOICE_HOME@|$(sed_repl_escape "$HOME")|g" \
        "$TEMPLATE" > "$tmp"

    # Insert word-split extra flags as <string> elements before ProgramArguments'
    # closing </array> (the only <array> in the plist). The fragment travels via a
    # file because BSD awk rejects newlines in -v string assignments.
    if [[ -n "$EXTRA_ARGS" ]]; then
        local arg
        for arg in $EXTRA_ARGS; do
            printf '        <string>%s</string>\n' "$(xml_escape "$arg")" >> "$frag"
        done
        awk -v frag="$frag" '
            /<\/array>/ && !done {
                while ((getline line < frag) > 0) print line
                done=1
            }
            { print }
        ' "$tmp" > "$out"
    else
        cp "$tmp" "$out"
    fi

    plutil -lint "$out" >/dev/null
    rm -f "$tmp" "$frag"
    log "rendered $out (label=$LABEL listen=$LISTEN)"
}

port_of_listen() {
    local addr="$1"
    printf '%s' "${addr##*:}"
}

port_in_use() {
    local port="$1"
    [[ "$port" =~ ^[0-9]+$ ]] || return 1
    lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1
}

cmd_install() {
    local force="${1:-}"
    if [[ ! -x "$DAEMON_BIN" ]]; then
        log "daemon binary not executable at $DAEMON_BIN; building from $REPO_ROOT/engine"
        (cd "$REPO_ROOT/engine" && go build -o "$DAEMON_BIN" ./cmd/holovoice-daemon) \
            || die "go build failed"
    fi
    [[ -x "$DAEMON_BIN" ]] || die "daemon binary missing or not executable: $DAEMON_BIN"

    local port
    port="$(port_of_listen "$LISTEN")"
    if port_in_use "$port"; then
        if [[ "$force" != "--force" && "${HOLOVOICE_SKIP_PORT_CHECK:-0}" != "1" ]]; then
            die "TCP port $port is already listening (a manually started holovoice-daemon or another process). Stop it first, or re-run with --force / HOLOVOICE_SKIP_PORT_CHECK=1."
        fi
        log "port $port already in use; continuing because --force/HOLOVOICE_SKIP_PORT_CHECK is set"
    fi

    mkdir -p "$HOME/Library/LaunchAgents"
    render_plist "$PLIST_DST"

    # Replace any previously loaded agent with the same label.
    launchctl bootout "gui/$UID_NUM/$LABEL" >/dev/null 2>&1 || true
    launchctl bootstrap "gui/$UID_NUM" "$PLIST_DST" || die "launchctl bootstrap failed"
    launchctl enable "gui/$UID_NUM/$LABEL" >/dev/null 2>&1 || true
    launchctl kickstart -k "gui/$UID_NUM/$LABEL" || die "launchctl kickstart failed"
    sleep 1
    cmd_status || true
    log "installed and started $LABEL"
    log "plist: $PLIST_DST"
    log "logs:  $LOG_DIR/holovoice-daemon.out.log and .err.log"
    log "worker dependency: run engine/local_asr/worker.py separately (127.0.0.1:9489 HTTP / 9490 WS); the daemon waits for it."
}

cmd_uninstall() {
    launchctl bootout "gui/$UID_NUM/$LABEL" >/dev/null 2>&1 || true
    if [[ -f "$PLIST_DST" ]]; then
        rm -f "$PLIST_DST"
        log "removed $PLIST_DST"
    else
        log "no installed plist at $PLIST_DST"
    fi
    log "agent $LABEL unloaded; logs retained in $LOG_DIR"
}

cmd_status() {
    if launchctl print "gui/$UID_NUM/$LABEL" >/tmp/holovoice-launchctl-status.$$ 2>&1; then
        grep -E "^\s*(state|pid|last exit code)\s*=" /tmp/holovoice-launchctl-status.$$ || true
    else
        log "$LABEL is not loaded"
    fi
    rm -f /tmp/holovoice-launchctl-status.$$
    local port
    port="$(port_of_listen "$LISTEN")"
    if curl -fsS --max-time 2 "http://127.0.0.1:$port/api/v1/health" 2>/dev/null \
        | python3 -c 'import sys,json; h=json.load(sys.stdin); print("health: ok version=%s provider=%s auth=%s" % (h.get("version"), h.get("provider"), h.get("auth",{}).get("mode")))' 2>/dev/null; then
        return 0
    fi
    log "health check failed on 127.0.0.1:$port (daemon may still be starting or the worker is absent)"
    return 1
}

case "${1:-}" in
    install)
        shift
        cmd_install "${1:-}"
        ;;
    uninstall|remove)
        cmd_uninstall
        ;;
    status)
        cmd_status
        ;;
    render)
        [[ -n "${2:-}" ]] || die "usage: $0 render <out.plist>"
        render_plist "$2"
        ;;
    -h|--help|help)
        sed -n '2,26p' "$0" | sed 's/^# \{0,1\}//'
        ;;
    *)
        die "unknown command '${1:-}'; expected install | uninstall | status | render"
        ;;
esac
