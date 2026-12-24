import React from "react";
import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from "remotion";

export interface TurntableShowcaseProps {
  title: string;
  deviceLabel: string;
  qualityLabel: string;
  triangleCount: number;
  dimensionsMm: string;
}

export const TurntableShowcase: React.FC<TurntableShowcaseProps> = ({
  title,
  deviceLabel,
  qualityLabel,
  triangleCount,
  dimensionsMm,
}) => {
  const frame = useCurrentFrame();
  const { fps, durationInFrames } = useVideoConfig();

  const enter = spring({ frame, fps, config: { damping: 24, stiffness: 140, mass: 1 } });
  const azimuthDeg = interpolate(frame, [0, durationInFrames], [0, 360]);

  return (
    <AbsoluteFill
      style={{
        backgroundColor: "#111315",
        color: "#ECEFF2",
        fontFamily: "Plus Jakarta Sans, Roboto, system-ui, sans-serif",
        padding: 56,
        justifyContent: "space-between",
      }}
    >
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "baseline", opacity: enter }}>
        <div>
          <div style={{ fontSize: 34, fontWeight: 600, letterSpacing: "-0.02em" }}>{title}</div>
          <div style={{ fontSize: 18, color: "#A6B0BC", marginTop: 6 }}>{deviceLabel}</div>
        </div>
        <div
          style={{
            fontFamily: "JetBrains Mono, monospace",
            fontSize: 18,
            color: "#E58B47",
            border: "1px solid #2E343D",
            backgroundColor: "#181B1F",
            borderRadius: 10,
            padding: "10px 16px",
          }}
        >
          {qualityLabel} · {Math.round(azimuthDeg)}°
        </div>
      </div>

      <div
        style={{
          flex: 1,
          margin: "32px 0",
          border: "1px solid #2E343D",
          borderRadius: 14,
          backgroundColor: "#0D0F12",
          display: "flex",
          alignItems: "center",
          justifyContent: "center",
          position: "relative",
        }}
      >
        <svg width="420" height="420" viewBox="-210 -210 420 420" aria-label="360 degree scan preview">
          <ellipse cx="0" cy="128" rx="150" ry="38" fill="none" stroke="#4BB582" strokeWidth="2.5" strokeDasharray="16 6" />
          <g transform={`rotate(${Math.sin((azimuthDeg * Math.PI) / 180) * 6})`}>
            <path
              d="M -42 -118 C -58 -60, -76 28, -56 108 L 56 108 C 76 28, 58 -60, 42 -118 Z"
              fill="#C89268"
              stroke="#ECEFF2"
              strokeWidth="2"
              opacity={0.92}
            />
          </g>
        </svg>
      </div>

      <div style={{ display: "flex", gap: 40, fontFamily: "JetBrains Mono, monospace", fontSize: 18, color: "#A6B0BC" }}>
        <span>Üçgen: <strong style={{ color: "#ECEFF2" }}>{triangleCount.toLocaleString("tr-TR")}</strong></span>
        <span>Ölçü: <strong style={{ color: "#ECEFF2" }}>{dimensionsMm}</strong></span>
      </div>
    </AbsoluteFill>
  );
};
