#!/usr/bin/env bash
# Run under agent-gui only. The pinned GLFW uses X11 and needs its own
# Xwayland with a GPU-backed headless compositor for meaningful frame times.
set -euo pipefail
: "${SWAYSOCK:?Run inside agent-gui}" "${WAYLAND_DISPLAY:?}" "${XDG_RUNTIME_DIR:?}"
[[ $SWAYSOCK == "$XDG_RUNTIME_DIR"/sway-ipc.* && $XDG_RUNTIME_DIR == */agent-gui-* ]] ||
    { echo 'Run inside agent-gui' >&2; exit 2; }
(( $# )) || { echo 'Expected a foreground command' >&2; exit 2; }

export XDG_RUNTIME_DIR="$XDG_RUNTIME_DIR/client"
mkdir -m700 "$XDG_RUNTIME_DIR"
unset DISPLAY SWAYSOCK WAYLAND_DISPLAY
printf '%s\n' 'output * mode 1600x900' 'xwayland disable' >"$XDG_RUNTIME_DIR/sway.conf"
WLR_RENDER_DRM_DEVICE="${WLR_RENDER_DRM_DEVICE:-/dev/dri/renderD128}" \
    WLR_BACKENDS=headless WLR_RENDERER=gles2 WLR_LIBINPUT_NO_DEVICES=1 \
    sway -c "$XDG_RUNTIME_DIR/sway.conf" >"$XDG_RUNTIME_DIR/sway.log" 2>&1 &
sid=$!
cleanup() {
    if [[ -n ${xid:-} ]]; then
        kill "$xid" 2>/dev/null || :
        wait "$xid" 2>/dev/null || :
    fi
    kill "$sid" 2>/dev/null || :
    wait "$sid" 2>/dev/null || :
}
trap cleanup EXIT
for n in {1..100}; do
    for w in "$XDG_RUNTIME_DIR"/wayland-*; do
        sock="$XDG_RUNTIME_DIR/sway-ipc.$UID.$sid.sock"
        if [[ -S $sock && -S $w ]]; then
            export SWAYSOCK=$sock WAYLAND_DISPLAY=${w##*/}
            if swaymsg -t get_outputs >/dev/null 2>&1; then break 2; fi
        fi
    done
    kill -0 "$sid" 2>/dev/null || break
    sleep .05
done
if ! swaymsg -t get_outputs >/dev/null 2>&1; then
    cat "$XDG_RUNTIME_DIR/sway.log" >&2
    exit 1
fi

export XAUTHORITY="$XDG_RUNTIME_DIR/xauth"
touch "$XAUTHORITY"
cookie=$(mcookie)
# Supply the server's cookie before it chooses a free display number.
printf 'add :9999 . %s\n' "$cookie" | xauth -q
Xwayland -displayfd 3 -auth "$XAUTHORITY" -nolisten tcp -noreset -geometry 1280x720 \
    3>"$XDG_RUNTIME_DIR/num" >"$XDG_RUNTIME_DIR/xwayland.log" 2>&1 &
xid=$!
for n in {1..100}; do
    [[ -s $XDG_RUNTIME_DIR/num ]] && break
    kill -0 "$xid" 2>/dev/null || break
    sleep .05
done
if ! read -r display <"$XDG_RUNTIME_DIR/num" || [[ ! $display =~ ^[0-9]+$ ]]; then
    cat "$XDG_RUNTIME_DIR/xwayland.log" >&2
    exit 1
fi
export DISPLAY=":$display"
printf 'add %s . %s\n' "$DISPLAY" "$cookie" | xauth -q
unset cookie
if ! unshare -Urn glxinfo -B | grep 'Accelerated: yes' >&2; then
    cat "$XDG_RUNTIME_DIR/xwayland.log" >&2
    exit 1
fi
"$@"
