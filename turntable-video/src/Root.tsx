import React from "react";
import { Composition } from "remotion";
import { TurntableShowcase } from "./TurntableShowcase";

export const RemotionRoot: React.FC = () => {
  return (
    <Composition
      id="Kalip3DTurntable"
      component={TurntableShowcase}
      durationInFrames={180}
      fps={30}
      width={1280}
      height={720}
      defaultProps={{
        title: "Kalıp 3D — Seramik Vazo Taraması",
        deviceLabel: "Honor Magic 8 Pro Ön 3D ToF / Meta Quest 3",
        qualityLabel: "En kaliteli (2.5 mm)",
        triangleCount: 28450,
        dimensionsMm: "126 × 188 × 126 mm",
      }}
    />
  );
};
