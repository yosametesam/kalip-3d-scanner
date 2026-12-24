# Kalıp 3D

Honor Magic 8 Pro'nun ön Kızılötesi / 3D ToF biyometri derinlik kamerasını ve Meta Quest 3'ün çift stereo Passthrough + Environment Depth sensörlerini yüklü olduğu cihaza göre otomatik algılayıp kullanan, cihaz içi 3D hacimsel (TSDF + Marching Tetrahedra) obje tarama uygulaması ve WebGL 2.0 stüdyosu.

---

## Temel Özellikler

### 1. Cihaza Göre Otomatik Sensör Yönlendirmesi (`DeviceSensorRouter`)
Tek bir Android APK paketi her iki donanım sınıfında da çalışır ve başlangıçta donanımı otomatik algılar:

| Hedef Cihaz | Algılama Kriteri | Kullanılan Sensör ve API Hattı | İzinler |
|---|---|---|---|
| **Honor Magic 8 Pro** (Android 16 / MagicOS 10) | `HONOR` üretici/model + ön `LENS_FACING_FRONT` derinlik/monokrom fiziksel kameraları | Android Camera2 `ImageFormat.DEPTH16` (13-bit mm + 3-bit güven) + `REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME` (ön IR) + 50MP ön RGB doku eşleme + 6DoF IMU (`TYPE_ROTATION_VECTOR`) | `android.permission.CAMERA` |
| **Meta Quest 3 / 3S** (Horizon OS v74+) | `com.oculus.feature.PASSTHROUGH` veya Camera2 vendor tag `com.meta.extra_metadata.camera_source == 0` | Horizon OS Passthrough Camera API (Sol/Sağ stereo RGB `position == 0/1`, `LENS_POSE_TRANSLATION` kalibreli baz mesafesi, alt-piksel SAD stereo derinlik) + OpenXR `XR_META_environment_depth` giriş köprüsü | `android.permission.CAMERA`, `horizonos.permission.HEADSET_CAMERA` |
| **Genel Android / Web Stüdyo** | Standart Camera2 derinlik veya WebXR `immersive-ar` | Camera2 `DEPTH16` / WebXR Depth Sensing veya donanımsız doğrulama için açıkça etiketlenmiş **Kalibrasyon Simülatörü** | `android.permission.CAMERA` |

### 2. Üç Tarama Kalitesi Seçeneği (`ScanQualityPreset`)
Her kalite kademesi farklı TSDF voksel çözünürlüğü, gürültü giderme geçişi ve ağ yoğunluğu üretir:

| Kalite | Voksel Boyutu | Android TSDF Izgarası | Filtre & Yüzey İyileştirme | Hedef FPS | Kullanım Senaryosu |
|---|---|---|---|---|---|
| **Hızlı** (`fast`) | `8.0 mm` | `48³` | Doğrudan ham TSDF | `30 FPS` | Hızlı önizleme, büyük nesne/alan yakalama |
| **Ortalama** (`balanced`) | `4.5 mm` | `80³` | 1× Kenar koruyan Bilateral + 1× Taubin | `20 FPS` | Günlük metrik obje taramaları (varsayılan) |
| **En Kaliteli** (`ultra`) | `2.5 mm` | `120³` | 2× Bilateral + 2× Taubin + ince normal hesabı | `12 FPS` | Honor ön 3D ToF ile yakın mesafe yüksek detay |

### 3. Gerçek Cihaz İçi 3D Yeniden Oluşturma ve Dışa Aktarma
- **Bilateral Derinlik Filtresi**: ToF uçan piksel ve stereo benek gürültüsünü nesne kenarlarını bozmadan temizler.
- **Hacimsel TSDF Füzyonu** (`TsdfVolume`): Ağırlıklı ortalama ile derinlik + RGB yüzey rengi birleştirme ve 36 sektörlü **360° kapsama halkası** takibi.
- **Su Geçirmez İzoyüzey Çıkarımı** (`MarchingTetrahedraExtractor`): Kuhn 6-tetrahedra ayrışımı ile çatlak içermeyen, kaynaklı indeksli ve dışa dönük normalli 3D üçgen ağı.
- **Taubin Yüzey Yumuşatma** (`MeshPostProcessor`): Nesnenin milimetrik boyutlarını büzmeden yüzey dalgalanmalarını giderir ve `G × Y × D mm` ölçü kumpası çıkarır.
- **Standart 3D Çıktı Formatları**:
  - **glTF 2.0 Binary (`.glb`)** — Blender, Meta Quest, Android Scene Viewer ve Web ile doğrudan uyumlu
  - **Stanford (`.ply`)** — Renkli köşe noktaları ve üçgen yüzeyler
  - **Wavefront (`.obj`)** — Köşe renkli ve normalli evrensel 3D ağ
  - **Binary (`.stl`)** — 3D yazıcı ve CAD yazılımları için hazır ikili STL
  - **360° Döner Video (`.webm` + Remotion bileşimi)** — Tarama sunumu için 360° video kaydı

---

## Tasarım ve Uygulanan Skill Kuralları

Tasarım sistemi `tokens/*.json` (W3C DTCG 2025.10) tek kaynak dosyasından hem CSS (`web-studio/styles/tokens.css`) hem Android Kotlin (`DesignTokens.kt`) çıktılarına derlenir:
- **Optik Metroloji Kimliği**: Koyu stüdyo arduvaz zemini (`#111315`, ton bazlı yüzey basamakları, gölgesiz koyu katmanlar), kızılötesi/lazer kalibrasyon bakır vurgusu (`#E58B47` koyu / `#A94E12` açık) ve tam koyu/açık tema paritesi (24/24 çift WCAG 2.2 AA doğrulamalı).
- **Akıcı Hareket & Telemetri**: `franciscop/ola` ile gerçek zamanlı titreşimsiz sayısal enterpolasyon, `motiondivision/motion` esinli sönümlü yay fiziği (`motion-spring.js`), Emil Kowalski özel eğrileri (`cubic-bezier(0.23, 1, 0.32, 1)`), `scale(0.97)` basma tepkisi ve `prefers-reduced-motion` desteği.
- **Uyarlanabilir Ergonomi**: Honor Magic 8 Pro dikey telefon görünümünde alt çekmece ve ≥ 48 dp dokunma hedefleri; Meta Quest 3 yatay XR panelinde sol gezinme rayı, tam merkez WebGL 2.0 sahnesi ve sağ denetçi paneli.

---

## Proje Yapısı

```text
kalip-3d/
├── design/                  # brief.md, DESIGN.md, contrast-pairs.txt (WCAG 2.2 AA)
├── tokens/                  # W3C DTCG tasarım token'ları ve CSS/Kotlin derleyicisi
├── android-app/             # Honor Magic 8 Pro & Meta Quest 3 yerel Android (Kotlin) APK projesi
│   ├── build-apk-offline.sh # aapt2 + kotlinc + d8 + zipalign + apksigner tam APK derleyici
│   ├── run-unit-tests.sh    # Kotlin JUnit 4 sensör & TSDF test koşucusu
│   └── app/src/main/java/com/kalip3d/scanner/
│       ├── device/          # DeviceProfile, DeviceSensorRouter
│       ├── sensor/          # HonorFrontTofCapture, Quest3PassthroughCapture, StereoDepthEstimator, ImuPoseTracker
│       ├── reconstruction/  # ScanQualityPreset, DepthFrameProcessor, TsdfVolume, MarchingTetrahedraExtractor, MeshPostProcessor, MeshExporters
│       ├── session/         # ScanSessionController
│       └── bridge/          # NativeScannerBridge
├── web-studio/              # Sıfır-CDN WebGL 2.0 3D tarama & inceleme stüdyosu (APK içine de gömülü)
└── turntable-video/         # Remotion 360° 3D tarama sunum bileşimi
```

---

## Derleme ve Test Komutları

```bash
# 1. Tasarım token'larını CSS ve Android Kotlin'e derle
python3 tokens/compile_tokens.py

# 2. Android Kotlin birim & entegrasyon testlerini çalıştır (11 test)
./android-app/run-unit-tests.sh

# 3. İmzalı Android APK dosyasını oluştur (Honor Magic 8 Pro & Meta Quest 3)
./android-app/build-apk-offline.sh
# Çıktı: android-app/app/build/outputs/apk/debug/kalip3d-debug.apk

# 4. Web Studio 3D yeniden oluşturma & dışa aktarma testlerini çalıştır
node --test web-studio/tests/engine.test.mjs

# 5. Playwright + Headless Chrome çoklu ekran E2E ve görsel QA testlerini çalıştır
python3 web-studio/tests/e2e-visual-qa.py
```

### APK Kurulumu (Honor Magic 8 Pro veya Meta Quest 3)
```bash
adb install -r android-app/app/build/outputs/apk/debug/kalip3d-debug.apk
```

### Yerel Web Stüdyosu Önizleme
```bash
python3 -m http.server 8080 --directory web-studio
```

---

## Lisans
MIT — `web-studio/js/vendor/ola.js` dosyası MIT lisanslı [`franciscop/ola`](https://github.com/franciscop/ola) kütüphanesini içerir.
