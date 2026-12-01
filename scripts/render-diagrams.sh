#!/usr/bin/env bash
# Renders docs/diagrams/*.mmd to docs/images/*.png with mermaid-cli in Docker (make diagrams).
#
# mermaid-cli scales a PNG to fit its page (or to --size), which shrinks wide diagrams until the text
# is unreadable. So each diagram is first rendered as SVG to find its natural size, then as a PNG at
# twice that size: sharp on high-DPI screens, with the text the same size relative to the diagram.
set -euo pipefail
cd "$(dirname "$0")/../docs"
image=minlag/mermaid-cli
tmp=$(mktemp -d diagrams.XXXXXX)
trap 'rm -rf "$tmp"' EXIT
for src in diagrams/*.mmd; do
  name=$(basename "$src" .mmd)
  run() { docker run --rm -u "$(id -u):$(id -g)" -v "$PWD":/data "$image" -q -c /data/diagrams/config.json "$@"; }
  run -i "/data/$src" -o "/data/$tmp/$name.svg"
  # viewBox="x y width height": the larger of width and height, doubled
  size=$(grep -o 'viewBox="[^"]*"' "$tmp/$name.svg" | head -1 | awk -F'[" ]' '{w=$4; h=$5; m=(w>h?w:h); printf "%d", m*2}')
  run -i "/data/$src" -o "/data/images/$name.png" -b white --size "$size"
  echo "images/$name.png"
done
