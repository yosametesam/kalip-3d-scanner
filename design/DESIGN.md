# Kalıp 3D — Design System & Architecture Record

## Direction
- **Primary language**: `tr`
- **Anchor type**: Live interactive 3D spatial viewport (product-first)
- **Visual lineage**: Optical metrology instruments (Leica BLK, Creaform), darkroom camera interfaces (Hasselblad Phocus), and mobile 3D reality capture tools (Polycam, Scaniverse, KIRI Engine).
- **Palette**: Calibrated cool slate ground (`#111315` dark / `#F4F5F6` light), tonal surface ladder (`+3% L` per step, zero shadows on dark), warm optical copper brand accent (`#E58B47` dark / `#A94E12` light) derived from infrared/laser optical instrumentation. Zero pure black (`#000`), zero pure white text on dark (`#fff`), zero purple/indigo defaults.
- **Typography**: `Plus Jakarta Sans` / `Roboto` (Android system family) for interface controls and prose, paired with `JetBrains Mono` / `tabular-nums` strictly for numeric metrology telemetry (millimeter depth, triangle counts, voxel size, FPS). Sentence case everywhere; no tracked all-caps eyebrows.

## Adaptive Platform Ergonomics
- **Honor Magic 8 Pro (Compact Android Portrait `<= 640px`)**: Edge-to-edge live 3D viewport, compact top hardware sensor strip, bottom tactile shutter dock with segmented quality selector (`Hızlı` / `Ortalama` / `En Kaliteli`), and bottom sheet for export & sensor diagnostics. Minimum 48dp touch targets; honors Android edge-to-edge window insets and system Back gesture.
- **Meta Quest 3 (Expanded Horizon OS XR Panel `>= 900px`)**: Slim left navigation rail (Tara, İncele, Sensör, Dışa Aktar), full central WebGL 2.0 viewport, solid 320px right inspector panel separated by a 1px hairline border (zero floating glass panels), enlarged hit targets for hand pinch and controller rays.

## Motion Grammar (Emil Kowalski + Motion + Ola)
- **Telemetry interpolation**: `franciscop/ola` smooth cubic Hermite real-time interpolation for streaming depth distance, FPS, coverage percentage, and camera orbit damping — zero twitching or harsh corner jumps on mid-flight updates.
- **UI transitions**: Explicit property transitions only (`transform`, `opacity`, `background-color`, `border-color`); `--motion-easeOut: cubic-bezier(0.23, 1, 0.32, 1)`; press detent `scale(0.97)` in `140ms`; sheets/popovers enter from `scale(0.96) + opacity: 0` (never `scale(0)`); hover motion gated behind `@media (hover: hover) and (pointer: fine)`; reduced-motion path collapses spatial motion to gentle fades.
- **Spring physics**: Damped harmonic oscillator solver (`motion-spring.js`) drives the quality preset sliding thumb and shutter detent.

## Skill Integration Map
| Source Skill / Library | Applied In |
|---|---|
| `franciscop/ola` | Bundled in `web-studio/js/vendor/ola.js` for real-time telemetry & orbit smoothing |
| `motiondivision/motion` | Spring physics solver (`motion-spring.js`) + hardware-accelerated transform choreography |
| `remotion-dev/skills` | `turntable-video/` Remotion 3D showcase composition + in-app WebM turntable export |
| `emilkowalski/skills` | Exact `cubic-bezier(0.23, 1, 0.32, 1)`, press `scale(0.97)`, no `scale(0)`, no `transition: all`, reduced motion |
| `pbakaus/impeccable` | Android M3 edge-to-edge, 48dp targets, adaptive phone/XR rail, Operate mode restraint |
| `agshinrajabov/no-slop-design` | W3C DTCG `tokens/*.json` -> CSS & Kotlin compiler, `contrast.py` WCAG AA verification, `slop_lint.py` audit |
| `Nutlope/hallmark` | Dark/light token parity, zero pure `#000`/`#fff`, zero eyebrows/middle-dots/arrows |
| `Leonxlnx/taste-skill` | Concrete interactive default, plain Turkish copy, real visual comparison between presets |
| `LeoStehlik/no-slop-ui` | 1px hairline separation, solid inspector rail, honest hardware vs simulator indicator |
| `prathameshagrawal/design-anti-slop` | 3-layer conceptual/structural/visual audit — zero hollow marketing claims |
| `anthropics/skills` | Distinct copper/slate metrology identity, disciplined restraint, single memorable viewport anchor |
| `nextlevelbuilder/ui-ux-pro-max-skill` | Accessibility-first keyboard focus, ARIA labels, dark/light contrast, safe areas |

## Verification Gate
- **Contrast (`contrast.py`)**: 24/24 dark & light token pairs pass WCAG 2.2 AA (`4.78:1` to `17.63:1`).
- **Anti-Slop Lint (`slop_lint.py`)**: Grade **B** (`1.3` weighted findings / 1k lines; `0` HIGH findings, `0` startup-default fonts, `0` focus-outline removals; single earned MED is telemetry/sensor facts in an Operate-mode metrology tool).
- **Android Kotlin Engine & APK**: 11/11 JUnit 4 tests passed; `kalip3d-debug.apk` (778 KB) aligned and signed with APK Signature Scheme v3 (`apksigner verify: Verifies`).
- **Web Studio Engine & Playwright E2E**: 5/5 Node.js engine/exporter tests passed; Playwright headless Chrome passed with `0` console errors and `0` page errors across `1280×800` (Dark + Light), `1440×900` (Meta Quest 3 XR), and `412×915` (Honor Magic 8 Pro Mobile Portrait), verifying monotonic triangle scaling (`Fast: 9,676` -> `Balanced: 27,180` -> `Ultra: 56,256`) and `.glb` export.
