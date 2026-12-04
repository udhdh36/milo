# Milo Mobile 16:9 Promo Video (Remotion + Custom 128 BPM Audio)

Full-native, zero-vocal, beat-synced promotional video project for **Milo Android Mobile** (`1920×1080`, `60fps`, `45.000s`, `128 BPM / 24 Bars`).

## Project Structure

- `scripts/extract_assets.py` — Extracts verbatim Milo SVG icons, brand logos, launcher mascot, and all **50 real Grokbot vector paths** directly from the Milo repository.
- `audio/generate_audio.py` — Pure-instrumental `128 BPM` F-minor-9 electronic track + diegetic UI Foley percussion synthesizer (with surgical `0.43s` dead-silence breakdown at `0:22.04–0:22.47` before the Main Drop). Outputs `public/milo_promo_master.wav` & `audio/beat_markers.json`.
- `src/scenes/` — 6 beat-locked Acts:
  1. `Act1Awaken.tsx` (`0:00.0 – 0:07.5`): Obsidian twin-capsule eye wake-up & QR `Noise_NK-v2` E2EE pairing
  2. `Act2Engines.tsx` (`0:07.5 – 0:15.0`): Floating Morph Composer, 4-engine switcher, Reasoning Trace & Subagents track
  3. `Act3Approval.tsx` (`0:15.0 – 0:22.5`): Breakdown spotlight on Approval Card & 0.43s dead-silence decision tap
  4. `Act4ASwarm.tsx` (`0:22.5 – 0:30.0`): Main Drop 50 Grokbot strobe wall, Chief of Staff roundtable, **Pull-Down Dark Mini-Programs Shelf**, and Live Browser Takeover
  5. `Act4BCraft.tsx` (`0:30.0 – 0:37.5`): **Pull-Down Dark Plugin Vault** (live MCP/Notion toggles), Tibo magnetic Drag-to-Dock, Porcelain ↔ Obsidian beat flips, and Tri-Device sync
  6. `Act5Outro.tsx` (`0:37.5 – 0:45.0`): Quiet Luxury brand lockup & final mascot wink

## Commands

```bash
# 1. Regenerate 128 BPM instrumental + UI SFX master track
python3 audio/generate_audio.py

# 2. Live interactive preview in Remotion Studio
npm run studio

# 3. Render 1080p 60fps H.264 MP4
npm run render
```
