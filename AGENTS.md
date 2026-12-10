# RunRender (Minecraft 26.1.2) — Chuẩn Kỹ thuật

Stack: **Java 25**, **Minecraft `26.1.2`**, **NeoForge `26.1.2.130`**, **ModDevGradle `2.0.149`**, **Gradle Wrapper `9.2.1`**.

## 1. Cấu trúc module & ranh giới

- **`src/core/java` (`:core`):** Mô phỏng VDF v2, toán học, vòng đời phase, snapshot và nội suy thuần JVM.
  - Biên dịch với `-Xlint:all -Werror`; kiểm soát bằng `:core:allocationTest`, `:core:jacocoTestCoverageVerification`, `:core:verifyCoreBoundary`.
  - Cấm import: `net.minecraft`, `net.neoforged`, `net.minecraftforge`, `net.fabricmc`, `com.mojang`, `org.lwjgl`, `org.joml`, `dev.runrender.runtime`, `dev.runrender.engine`, `dev.archetype`.
  - Phụ thuộc một chiều: `model` độc lập; `definition` không phụ thuộc `playback`/`simulation`/`presentation`; `presentation` không phụ thuộc `definition`/`playback`/`simulation`; `simulation` không phụ thuộc `definition`/`playback`.
- **`src/engine/java` (`:engine`):** Luật skill v2 thuần JVM (năng lượng, cooldown, tụ lực, đường đạn, va chạm, status, passive, reaction). Kiểm soát bằng `:engine:verifyEngineBoundary` và `:engine:jacocoTestCoverageVerification`. Không phụ thuộc Minecraft, `:core` hoặc `:runtime`.
- **`src/runtime/java` (`:runtime`):** Tích hợp NeoForge/Minecraft (mạng, lệnh, phím bấm, HUD, Workbench UI, render client, điều phối gameplay phía server).
  - Server không mô phỏng hạt hay render VFX; server giữ toàn quyền quyết định gameplay (cast, quỹ đạo, va chạm, sát thương, xung lực).

## 2. Thiết kế VFX 3D

- Ưu tiên hình học 3D thực trong world-space: mô hình `.obj` (`MESH` / `GpuMeshCache`), thể tích 3D (`VOLUME` / `VolumeRaymarchPipeline`), ống/dải 3D (`RIBBON` `TUBE`), `DISTORTION`, hoặc mặt/vòng định hướng `ELEMENT` / `SURFACE`.
- Không dùng `BILLBOARD` hoặc mặt hướng camera dựng khung chính; chỉ dùng cho chi tiết phụ trợ nhỏ khi có lý do rõ ràng.
- Không chép lại mẫu VFX/skill cũ; chỉ dùng schema hiện hành tại `docs/schemas/runrender-vdf.schema.json` và `docs/schemas/runrender-skill.schema.json`.

## 3. Chuyển động & hiệu năng

- **Mô phỏng $\ge 120$ Hz:** `VfxPlayback` chia mỗi tick `0.05s` thành tối thiểu 6 substep (`MIN_VFX_FPS = 120`, `SUBSTEPS_PER_TICK = 6`), nội suy liên tục theo `partialTick` ở `extract`, xoay 3D bằng quaternion SLERP (`FrameInterpolator.slerpBasis`).
- **Ngân sách $\ge 60$ FPS:**
  - Zero-allocation trong steady-state ở tick/substep, nội suy, extract và draw (tái sử dụng buffer, mảng scratch, dữ liệu nguyên thủy).
  - Giới hạn số đỉnh/quad/slice/particle mỗi frame; giải phóng sạch GPU buffer/texture khi reload hoặc rời world.

## 4. Chính sách Shader

Custom shaders nằm tại `src/runtime/resources/assets/runrender/shaders/core/`: `distortion`, `gpu_mesh`, `soft_volume`, `volume_raymarch`, `volume_composite` (tự động fallback về vanilla khi `ShaderPackCompat.useCustomGpuPipelines() == false`).

Trước khi thêm, sửa, bật hoặc gỡ bất kỳ shader / `RenderPipeline` nào, phải nêu rõ lợi và hại:
- **Custom `RenderPipeline` + GLSL:**
  - *Lợi:* Xử lý trực tiếp trên GPU (ray-march 3D, khúc xạ framebuffer, Blinn-Phong + Fresnel trên static VBO), giảm tải CPU.
  - *Hại:* Dễ xung đột với Iris / shader pack (khác G-buffer/deferred pass, thiếu `USAGE_COPY_SRC`, lệch ánh sáng/bloom/sương mù).
- **`RenderTypes` vanilla (`SubmitCustomGeometryEvent`):**
  - *Lợi:* Tương thích tốt với Iris / shader pack và pipeline chuẩn của game.
  - *Hại:* Đẩy tính toán lên CPU và không đọc trực tiếp framebuffer/depth cho vật liệu chuyên biệt.

## 5. Công cụ & lệnh

Giữ ổn định `VdfWorkbenchScreen`, `VdfParameterScreen`, marker tọa độ, scrubber, khóa/lặp phase và các nhóm lệnh:
- `/vdf`: `play`, `phase`, `signal`, `ui`, `stop`, `perf`, `shaders`, `juice`
- `/vfx`: `spawn`, `attach`, `decal`, `debris`, `tether`, `trail`, `signal`, `param`, `stop`
- `/skill`: `list`, `inspect`, `reload`, `validate`, `select`, `cast`, `energy`, `cooldown`, `passive`

## 6. Lệnh build & kiểm tra

Chạy từ `E:\Runrender-26.1.2-main` với `JAVA_HOME` trỏ tới JDK 25:

- `:core`: `.\gradlew.bat :core:check --offline --no-daemon --console=plain --max-workers=1`
- `:engine`: `.\gradlew.bat :engine:check --offline --no-daemon --console=plain --max-workers=1`
- Toàn bộ suite + JAR: `.\gradlew.bat :core:check :engine:check :build --offline --no-daemon --console=plain --max-workers=1 --rerun-tasks`
- Server GameTests: `.\gradlew.bat -I src/integrationTest/immunity.gradle :runGameTestServer --offline --no-daemon --console=plain --max-workers=1`
- Client thật: `.\gradlew.bat :runClient`

### Cấu hình đo client chuẩn (`1920×1080`)

- Framebuffer bắt buộc: `1920×1080` (`fullscreen:false` hợp lệ miễn kích thước render thực tế là `1920×1080`). Không dùng số đo `1280×720` làm chuẩn so sánh.
- GPU bắt buộc: `NVIDIA GeForce RTX 3050 Ti Laptop GPU` (đối chiếu log khởi chạy, không đo trên Intel UHD).
- Cấu hình đồ họa khớp `run/client/options.txt`: `enableVsync:false`, `maxFps:260`, `renderDistance:12`, `guiScale:1`, `particles:1`, `biomeBlendRadius:0`.
- Shader pack: mặc định tắt khi đo mốc chuẩn 60 FPS; chỉ bật Iris/shader pack ở bài test tương thích và phải ghi rõ tên + version pack.

## 7. Chuẩn báo cáo

- Chỉ báo cáo kết quả từ lệnh đã chạy và file đã đọc sau lần sửa cuối; tách rõ phần đã kiểm offline với phần chưa chạy client/GPU/Iris thật.
- Mọi số đo FPS/GPU phải ghi kèm độ phân giải thực tế, tên GPU và trạng thái shader pack.
