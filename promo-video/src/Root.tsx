import React from "react";
import { Composition } from "remotion";
import { APPLE_FPS, APPLE_TOTAL_FRAMES, FULL_TOTAL_FRAMES, ULTIMATE_TOTAL_FRAMES } from "./appleBeat";
import { FPS, TOTAL_FRAMES } from "./beat";
import { MiloPromoLandscape } from "./MiloPromo";
import { MiloPromoApple34 } from "./MiloPromoApple34";
import { MiloPromoFull34 } from "./MiloPromoFull34";
import { MiloPromoReal34 } from "./MiloPromoReal34";
import { MiloPromoUltimate34, MiloPromoUltimate34EN } from "./MiloPromoUltimate34";

export const RemotionRoot: React.FC = () => {
  return (
    <>
      <Composition
        id="MiloPromoUltimate34"
        component={MiloPromoUltimate34}
        durationInFrames={ULTIMATE_TOTAL_FRAMES}
        fps={APPLE_FPS}
        width={1080}
        height={1440}
      />
      <Composition
        id="MiloPromoUltimate34EN"
        component={MiloPromoUltimate34EN}
        durationInFrames={ULTIMATE_TOTAL_FRAMES}
        fps={APPLE_FPS}
        width={1080}
        height={1440}
      />
      <Composition
        id="MiloPromoFull34"
        component={MiloPromoFull34}
        durationInFrames={FULL_TOTAL_FRAMES}
        fps={APPLE_FPS}
        width={1080}
        height={1440}
      />
      <Composition
        id="MiloPromoApple34"
        component={MiloPromoApple34}
        durationInFrames={APPLE_TOTAL_FRAMES}
        fps={APPLE_FPS}
        width={1080}
        height={1440}
      />
      <Composition
        id="MiloPromoReal34"
        component={MiloPromoReal34}
        durationInFrames={TOTAL_FRAMES}
        fps={FPS}
        width={1080}
        height={1440}
      />
      <Composition
        id="MiloPromoLandscape"
        component={MiloPromoLandscape}
        durationInFrames={TOTAL_FRAMES}
        fps={FPS}
        width={1920}
        height={1080}
      />
    </>
  );
};
