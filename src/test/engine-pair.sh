#!/usr/bin/env bash
# Two frozen clients and the same probe, loader, libraries and Vulkan flags.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${BTA_BUILD_DIR:?Set BTA_BUILD_DIR to a private build directory under ~/.cache}"
a=$(realpath -e "$1")
b=$(realpath -e "$2")
shift 2
result=$(mktemp -d "$BTA_BUILD_DIR/engine-XXXXXXXX")
echo "$result" >&2
pin=$(sha256sum "$a" "$b" "$BTA_BUILD_DIR/probe.jar")
i=0
for jar in "$a" "$b" "$b" "$a"; do
    ((++i))
    sha256sum --check --quiet <<<"$pin"
    flock /tmp/bta-opt-bench-20261220.lock /home/kenar/.local/bin/agent-gui \
        env PRISM="${PRISM:-/home/kenar/.local/share/PrismLauncher}" BTA_BUILD_DIR="$BTA_BUILD_DIR" \
        bash src/test/isolated-renderer.sh taskset -c 0,2,4,6 \
        python3 -u -c 'import runpy,resource;runpy.run_path("run.py",run_name="__main__");print("peak_rss_kb=",resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss)' \
        --candidate "$jar" --renderer vulkan --vk-swap --vk-packets --vk-cull --order B "$@" >"$result/$i.log"
done
sha256sum --check --quiet <<<"$pin"
python3 src/test/render_matrix.py --vulkan-pair "$result"/?.log >"$result/results.csv"
cat "$result/results.csv"
