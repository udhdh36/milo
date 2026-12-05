#!/usr/bin/env bash
# Zero-Flicker Isolated Metal GPU Renderer (4 independent --concurrency=1 Chromium processes!)
# Eliminates 100% of Chromium shared GPU tile-memory eviction while keeping blazing Metal speed.
set -euo pipefail

COMP="$1"
OUT_MP4="$2"
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

TMP_DIR="/tmp/zf_${COMP}"
rm -rf "$TMP_DIR"
mkdir -p "$TMP_DIR"

echo "=== [1/4] TypeScript check & single bundle for ${COMP} ==="
npx tsc --noEmit
npx remotion bundle src/index.ts --out-dir "$TMP_DIR/bundle" --log=error

echo "=== [2/4] Launching 4 isolated --concurrency=1 --gl=angle Metal GPU workers ==="
# Exact 1380-frame chunks aligned cleanly to scene cuts (0..1379, 1380..2759, 2760..4139, 4140..5519 = 5520 frames!)
npx remotion render "$TMP_DIR/bundle" "$COMP" "$TMP_DIR/part0.mp4" \
  --frames=0-1379 --gl=angle --concurrency=1 --muted --codec=h264 --crf=10 --pixel-format=yuv420p --log=error &
P0=$!
npx remotion render "$TMP_DIR/bundle" "$COMP" "$TMP_DIR/part1.mp4" \
  --frames=1380-2759 --gl=angle --concurrency=1 --muted --codec=h264 --crf=10 --pixel-format=yuv420p --log=error &
P1=$!
npx remotion render "$TMP_DIR/bundle" "$COMP" "$TMP_DIR/part2.mp4" \
  --frames=2760-4139 --gl=angle --concurrency=1 --muted --codec=h264 --crf=10 --pixel-format=yuv420p --log=error &
P2=$!
npx remotion render "$TMP_DIR/bundle" "$COMP" "$TMP_DIR/part3.mp4" \
  --frames=4140-5519 --gl=angle --concurrency=1 --muted --codec=h264 --crf=10 --pixel-format=yuv420p --log=error &
P3=$!

wait $P0 $P1 $P2 $P3
echo "=== [3/4] All 4 isolated chunks rendered! Checking chunk frame counts ==="
for i in 0 1 2 3; do
  NF=$(ffprobe -v error -select_streams v:0 -count_packets -show_entries stream=nb_read_packets -of csv=p=0 "$TMP_DIR/part${i}.mp4")
  echo "  part${i}.mp4 -> ${NF} frames"
  if [ "$NF" != "1380" ]; then
    echo "ERROR: part${i}.mp4 has $NF frames (expected 1380)!" >&2
    exit 1
  fi
done

cat > "$TMP_DIR/concat.txt" <<EOF
file '$TMP_DIR/part0.mp4'
file '$TMP_DIR/part1.mp4'
file '$TMP_DIR/part2.mp4'
file '$TMP_DIR/part3.mp4'
EOF

echo "=== [4/4] Finalizing seamless 5520-frame zero-B-frame BT.709 MP4 + 320k master audio ==="
ffmpeg -y -v error \
  -f concat -safe 0 -i "$TMP_DIR/concat.txt" \
  -i "$ROOT_DIR/public/milo_ultimate_master.wav" \
  -map 0:v:0 -map 1:a:0 \
  -c:v libx264 -crf 15 -preset slow -profile:v high -level 4.2 \
  -pix_fmt yuv420p -bf 0 -g 60 -keyint_min 60 -sc_threshold 0 \
  -colorspace bt709 -color_primaries bt709 -color_trc bt709 -color_range tv \
  -c:a aac -b:a 320k -ar 48000 \
  -movflags +faststart \
  -shortest \
  "$OUT_MP4"

rm -rf "$TMP_DIR"
echo "=== DONE: $OUT_MP4 ==="
ls -lh "$OUT_MP4"
ffprobe -v error -select_streams v:0 -show_entries stream=codec_name,profile,width,height,pix_fmt,r_frame_rate,avg_frame_rate,nb_frames,has_b_frames,color_space -show_entries format=duration,size -of default=noprint_wrappers=1 "$OUT_MP4"
