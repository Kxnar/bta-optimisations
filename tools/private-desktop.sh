#!/bin/bash
# private-desktop.sh COMMAND...: runs a command on a desktop of its own that nobody can see. The game cannot take the
# focus, the mouse or the clipboard of the real one. Needs Sway and Xwayland. REFRESH sets the refresh rate.
set -euo pipefail

runtime=$(mktemp -d "${XDG_RUNTIME_DIR:-/tmp}/bta-desktop-XXXXXX")
# Nothing below may know about the real desktop.
unset SWAYSOCK WAYLAND_DISPLAY DISPLAY
export XDG_RUNTIME_DIR=$runtime

cat >"$runtime/config" <<END
output * mode --custom 1920x1080@${REFRESH:-60}Hz
xwayland force
for_window [class=".*"] floating enable, border none
exec env | grep -E '^(DISPLAY|WAYLAND_DISPLAY)=' >$runtime/ready
END
WLR_BACKENDS=headless WLR_RENDERER=gles2 WLR_LIBINPUT_NO_DEVICES=1 sway -c "$runtime/config" >"$runtime/sway.log" 2>&1 &
sway=$!
trap 'kill "$sway" 2>/dev/null || true; wait "$sway" || true; rm -r -- "$runtime"' EXIT

for _ in {1..150}; do
    if [[ -f $runtime/ready && $(wc -l <"$runtime/ready") == 2 ]]; then
        set -a
        # shellcheck disable=SC1091
        . "$runtime/ready"
        set +a
        # Sway knows the number of the display before Xwayland listens there.
        if [[ -S /tmp/.X11-unix/X${DISPLAY#:} ]]; then
            "$@"
            exit
        fi
    fi
    sleep 0.05
done
echo 'Sway did not start:' >&2
cat "$runtime/sway.log" >&2
exit 1
