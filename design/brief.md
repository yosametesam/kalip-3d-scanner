# Kalıp 3D — Design Brief

- **Product**: Kalıp 3D — Cross-device 3D object scanner using Honor Magic 8 Pro's front Infrared / 3D ToF biometric depth camera and Meta Quest 3's dual stereo Passthrough & Environment Depth cameras, selected automatically by installed hardware.
- **Primary language**: Turkish (`tr`) with optional English (`en`) switch.
- **Audience**: 3D artists, product designers, makers, and XR developers scanning physical objects into watertight meshes (`.glb`, `.ply`, `.obj`, `.stl`).
- **Surface mode**: `Operate` (live spatial instrument & 3D mesh inspector).
- **Expression register**: `R2 Composed` + `I3 Interactive Instrument`.
- **Top user job**: Scan a physical object with live depth feedback at a chosen quality tier (**Hızlı**, **Ortalama**, **En Kaliteli**), inspect the reconstructed 3D mesh with real dimensions, and export directly.
- **One memorable thing**: The live WebGL 2.0 3D reconstruction stage with 360° coverage ring, real-time depth heatmap/mesh/wireframe shading, and tactile copper capture shutter that immediately produces an inspectable, exportable 3D model.
- **Anti-attributes**: No purple/violet neon gradients, no floating glassmorphism blur panels, no fake testimonials/metrics, no uppercase eyebrow labels, no card-in-card grids, no iOS chrome on Android, no `transition: all`, no `scale(0)` entrances.
- **Constraints**:
  - Single Android APK auto-routing Honor Magic 8 Pro (Android 16, front 3D ToF/IR) and Meta Quest 3 (Horizon OS v74+, dual stereo Passthrough Camera2 + OpenXR depth hook).
  - WCAG 2.2 AA contrast (>= 4.5:1 text, >= 3:1 controls) in both dark studio and light modes.
  - Touch / XR raycast targets >= 48×48dp / 48×48px with >= 8dp spacing.
  - Reduced motion (`prefers-reduced-motion: reduce`) supported across all animations.
