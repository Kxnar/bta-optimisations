#!/bin/bash
# Run inside agent-gui. The pinned GLFW distribution needs X11. Use a private
# hardware-accelerated Sway and its Xwayland, with no session sockets inherited.
set -euo pipefail
r=${XDG_RUNTIME_DIR:?}
[[ $r == /run/user/"$UID"/agent-gui-* && $HOME == "$r/home" ]] || {
    echo 'Run through agent-gui' >&2
    exit 2
}
: "${PRISM:?Set PRISM to the read-only launcher source directory}"
printf '%s\n' "output * mode --custom 1920x1080@${REFRESH:-60}Hz" 'xwayland force' 'for_window [class=".*"] floating enable, border none' \
    "exec env | grep -E '^(DISPLAY|WAYLAND_DISPLAY|SWAYSOCK)=' >$r/nested-env" >"$r/nested.conf"
unset SWAYSOCK WAYLAND_DISPLAY DISPLAY
WLR_BACKENDS=headless WLR_RENDERER=gles2 WLR_LIBINPUT_NO_DEVICES=1 sway -c "$r/nested.conf" >"$r/nested.log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true; wait "$pid" || true' EXIT
for i in {1..150}; do
    if [[ -s $r/nested-env ]]; then
        display=$(sed -n 's/^DISPLAY=//p' "$r/nested-env")
        if [[ $display =~ ^:[0-9]+$ && -S /tmp/.X11-unix/X${display#:} ]]; then
            WAYLAND_DISPLAY=$(sed -n 's/^WAYLAND_DISPLAY=//p' "$r/nested-env")
            export WAYLAND_DISPLAY DISPLAY=$display XDG_SESSION_TYPE=x11 ALSOFT_DRIVERS=null
            "$@"
            exit
        fi
    fi
    sleep 0.05
done
cat "$r/nested.log" >&2
exit 1
