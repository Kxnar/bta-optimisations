#!/usr/bin/env bash
# One isolated desktop and one fresh child VM per observation. Pass only
# disposable run.py worlds for the saved modes. Logs are retained under build/.
set -euo pipefail
cd "$(dirname "$0")/../.."
if (( $# < 4 )); then
    echo "Usage: $0 <resident-jar> <flat|stationary|moving> <RD> <six-letter-order> [seed-dir] [Vulkan options]" >&2
    exit 2
fi
resident=$(realpath -e "$1")
mode=$2
rd=$3
order=$4
shift 4
[[ $order =~ ^[SGV]{6}$ && $order == "$(rev <<<"$order")" && $order == *S* && $order == *V* && $order == *G* ]] ||
    { echo 'Expected two opposite-order triples such as SGVVGS' >&2; exit 2; }
case $mode in
    flat) route=(--render-route) ;;
    moving|stationary)
        [[ $rd == 8 ]] || { echo 'Use RD8 for the supplied saved replays' >&2; exit 2; }
        route=(--overworld --steady "$(realpath -e "$1")" --long-replay)
        shift
        if [[ $mode == moving ]]; then route+=(--moving-replay --steady-frames 16384); fi ;;
    *) echo 'Expected flat, moving or stationary' >&2; exit 2 ;;
esac
for option in "$@"; do
    case $option in
        --vk-swap|--vk-packets|--vk-cull|--hiz|--greedy) ;;
        *) echo "Unknown renderer option $option" >&2; exit 2 ;;
    esac
done
result=$(mktemp -d "$PWD/build/matrix-$mode-$rd-XXXXXXXX")
echo "$result" >&2
pin=$(sha256sum "$resident" build/libs/bta-optimisations-0.2.0.jar build/probe.jar)
for i in {0..5}; do
    kind=${order:i:1}
    args=(--order A)
    jvm=()
    case $kind in
        G) args+=(--baseline "$resident"); jvm=(JAVA_TOOL_OPTIONS=-Dbtaopt.renderer=gl) ;;
        V) args=(--order B "$@") ;;
    esac
    sha256sum --check --quiet <<<"$pin"
    /home/kenar/.local/bin/agent-gui flock /tmp/bta-opt-bench-20261220.lock \
        env PRISM="${PRISM:-/home/kenar/.local/share/PrismLauncher}" "${jvm[@]}" \
        bash src/test/isolated-renderer.sh taskset -c 0,2,4,6 \
        python3 -c 'import runpy,resource;runpy.run_path("run.py",run_name="__main__");print("peak_rss_kb=",resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss)' \
        --renderer vulkan --rd "$rd" "${route[@]}" "${args[@]}" >"$result/$i-$kind.log"
done
sha256sum --check --quiet <<<"$pin"
python3 src/test/render_matrix.py "$result"/?-?.log >"$result/results.csv"
echo "$result/results.csv"
