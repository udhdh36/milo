import React from "react";
import { AbsoluteFill, Audio, Sequence, staticFile } from "remotion";
import { Act1Awaken } from "./scenes/Act1Awaken";
import { Act2Engines } from "./scenes/Act2Engines";
import { Act3Approval } from "./scenes/Act3Approval";
import { Act4ASwarm } from "./scenes/Act4ASwarm";
import { Act4BCraft } from "./scenes/Act4BCraft";
import { Act5Outro } from "./scenes/Act5Outro";

/** Full 45.000s (2700 frames @ 60fps | 24 Bars @ 128 BPM) Widescreen 16:9 Promo Film */
export const MiloPromoLandscape: React.FC = () => {
  return (
    <AbsoluteFill style={{ backgroundColor: "#0B0B0E" }}>
      <Audio src={staticFile("milo_promo_master.wav")} />

      {/* Act 1: Bars 1-4 (0:00.00 - 0:07.50 | Frames 0..450) */}
      <Sequence from={0} durationInFrames={450}>
        <Act1Awaken />
      </Sequence>

      {/* Act 2: Bars 5-8 (0:07.50 - 0:15.00 | Frames 450..900) */}
      <Sequence from={450} durationInFrames={450}>
        <Act2Engines />
      </Sequence>

      {/* Act 3: Bars 9-12 (0:15.00 - 0:22.50 | Frames 900..1350) */}
      <Sequence from={900} durationInFrames={450}>
        <Act3Approval />
      </Sequence>

      {/* Act 4A: Bars 13-16 (0:22.50 - 0:30.00 | Frames 1350..1800) */}
      <Sequence from={1350} durationInFrames={450}>
        <Act4ASwarm />
      </Sequence>

      {/* Act 4B: Bars 17-20 (0:30.00 - 0:37.50 | Frames 1800..2250) */}
      <Sequence from={1800} durationInFrames={450}>
        <Act4BCraft />
      </Sequence>

      {/* Act 5: Bars 21-24 (0:37.50 - 0:45.00 | Frames 2250..2700) */}
      <Sequence from={2250} durationInFrames={450}>
        <Act5Outro />
      </Sequence>
    </AbsoluteFill>
  );
};
