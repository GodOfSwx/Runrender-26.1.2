# RunRender (Minecraft 26.1.2) — Quy tắc & Chuẩn Kỹ thuật

Dự án dùng **Java 25**, **Minecraft `26.1.2`**, **NeoForge `26.1.2.130`**, **ModDevGradle `2.0.149`** và **Gradle Wrapper `9.2.1`**.

## 1. Cấu trúc module & ranh giới bắt buộc

- **`src/core/java` (`:core`):** Mô phỏng VDF, toán học, vòng đời phase, snapshot và nội suy thuần JVM.
  - Biên dịch với `-Xlint:all -Werror`.
  - Task `:core:verifyCoreBoundary` cấm tuyệt đối import `net.minecraft`, `net.neoforged`, `net.minecraftforge`, `net.fabricmc`, `com.mojang`, `org.lwjgl`, `org.joml`, `dev.runrender.runtime`, `dev.runrender.engine`, `dev.archetype`, đồng thời giữ chiều phụ thuộc một chiều giữa các gói (`model` không phụ thuộc `definition`/`playback`/`simulation`/`presentation`; `definition` không phụ thuộc `playback`/`simulation`/`presentation`; `presentation` không phụ thuộc `definition`/`playback`/`simulation`; `simulation` không phụ thuộc `definition`/`playback`).
- **`src/engine/java` (`:engine`):** Luật skill thuần JVM (năng lượng, cooldown, tụ lực, đường đạn, toán học va chạm/cận chiến). Không phụ thuộc Minecraft hoặc `:core`/`:runtime`.
- **`src/runtime/java` (`:runtime`):** Tích hợp NeoForge/Minecraft (mạng, lệnh, phím bấm, HUD, Workbench UI, render client, điều phối gameplay phía server).
  - Server không chạy mô phỏng hạt hay render VFX, nhưng vẫn giữ quyền quyết định gameplay (thời điểm cast, đạn, va chạm, sát thương, xung lực di chuyển).

## 2. Quy tắc thiết kế hiệu ứng 3D thật (Không lạm dụng Billboard)

1. **Ưu tiên hình học 3D / mesh thật trong world-space:** Thân chính và cấu trúc chủ đạo của hiệu ứng phải ưu tiên dùng mô hình `.obj` 3D (`MESH` / `GpuMeshCache`), hình khối/ống/dải 3D thực hoặc mặt phẳng/vòng định hướng theo `ELEMENT` / `SURFACE` trong không gian thế giới.
2. **Hạn chế billboard và xoay theo camera:** Không lạm dụng `BILLBOARD`, `RADIAL` `CAMERA` hoặc dải 2D xoay mặt về camera để dựng khung chính của hiệu ứng. Chỉ dùng billboard hoặc mặt hướng camera cho chi tiết phụ trợ thật sự cần (như bụi mịn, tia lóe nhỏ, điểm sáng lõi) hoặc trường hợp đặc thù có lý do rõ ràng.
3. **Không phụ thuộc mẫu cũ:** Không chép lại các mẫu VFX/skill cũ hoặc tái đưa các primitive/hành vi đã loại bỏ (`BACKSTEP`, `CYCLONE`, `TUNNEL`) vào dự án trừ khi được yêu cầu rõ.

## 3. Quy tắc mượt chuyển động & hiệu năng ($\ge 120$ Hz mô phỏng, nội suy mượt theo FPS hiển thị)
    
1. **Hiển thị & mô phỏng mượt (vượt qua giới hạn 20 TPS của tick):**
   - Tick client của Minecraft chạy ở 20 TPS (`0.05s`), nên `VfxPlayback` phải băm nhỏ mô phỏng thành ít nhất **6 substep mỗi tick (`MIN_VFX_FPS = 120`, `SUBSTEPS_PER_TICK = 6`, tương đương `120 Hz` / `1/120s`)** và lưu chuỗi snapshot sub-tick để `extract` nội suy liên tục theo `partialTick` tương xứng FPS màn hình (không khóa trần hiển thị), không để khựng nấc hay gãy khúc theo dây cung `0.05s`.
   - Vị trí/góc nhìn của VFX bám entity/người chơi khi extract render phải nội suy mượt theo từng substep `120 Hz` và theo từng frame, và các phép xoay 3D phải đảm bảo nội suy trơn bằng quaternion SLERP (`FrameInterpolator.slerpBasis`).
2. **Giữ vững ngân sách hiệu năng $\ge 60$ FPS:**
   - **Zero-allocation ở hot path:** Không cấp phát heap mới trong steady-state của vòng lặp tick/substep, nội suy, render extract và draw; tái sử dụng buffer, mảng scratch và đóng gói dữ liệu nguyên thủy.
   - Kiểm soát số lượng đỉnh/quad/slice/particle trong mỗi frame và giải phóng sạch buffer/texture GPU khi reload hoặc rời world.

## 4. Chính sách về Shader (Phải nêu rõ lợi và hại)

Khi thêm, sửa, bật hoặc gỡ bỏ bất kỳ logic shader / `RenderPipeline` nào (như các shader trong `src/runtime/resources/assets/runrender/shaders/core/` gồm `distortion` và `gpu_mesh`, hoặc pass dùng `RenderTypes` vanilla), **bắt buộc phải giải thích rõ lợi và hại trước khi chốt phương án**:

- **Custom `RenderPipeline` + GLSL (`shaders/core/`):**
  - *Lợi:* GPU xử lý trực tiếp khúc xạ framebuffer nền (tán sắc R/G/B), đổ bóng Blinn-Phong + Fresnel rim trên static VBO, giảm tải tính đỉnh trên CPU.
  - *Hại:* Dễ xung đột khi dùng chung **Iris / shader pack** (khác layout G-buffer/deferred pass, không copy được target nếu thiếu `USAGE_COPY_SRC`, sai ánh sáng/bloom/sương mù hoặc mất hiệu ứng tùy pack).
- **`RenderTypes` vanilla của Minecraft (`SubmitCustomGeometryEvent`):**
  - *Lợi:* Tương thích tốt hơn với Iris/shader pack và các cấu hình pipeline chuẩn của game.
  - *Hại:* Phải đẩy tính toán biến đổi đỉnh/khúc xạ sang CPU và bị giới hạn các hiệu ứng đọc lại framebuffer hoặc vật liệu chuyên biệt.

## 5. Authoring UI & Công cụ xem trước

- Giữ ổn định `VdfWorkbenchScreen`, `VdfParameterScreen`, marker tọa độ, scrubber, khóa/lặp phase và hệ thống lệnh `/vdf` (`/vdf play|phase|signal|ui|stop|perf`) và `/vfx` (`/vfx spawn`, `/vfx attach`, `/vfx signal`, `/vfx param`, `/vfx stop`).

## 6. Lệnh build & kiểm tra bắt buộc

Chạy từ `D:\26.1.2` với `JAVA_HOME` trỏ tới JDK 25:

- Kiểm tra lõi + zero-alloc + coverage + boundary:
  `.\gradlew.bat :core:check --offline --no-daemon --console=plain --max-workers=1`
- Kiểm tra luật gameplay `:engine`:
  `.\gradlew.bat :engine:check --offline --no-daemon --console=plain --max-workers=1`
- Kiểm tra toàn bộ suite (`:core`, `:engine`, `:test` runtime) và đóng gói JAR:
  `.\gradlew.bat :core:check :build --offline --no-daemon --console=plain --max-workers=1 --rerun-tasks`
- Khởi chạy client thật để kiểm tra hiển thị 3D, độ mượt $\ge 60$ FPS hoặc test tương thích Iris/shader pack:
  `.\gradlew.bat :runClient`

### Môi trường test chuẩn trên client (Độ phân giải 1920×1080 — khớp môi trường người dùng)

Mọi lần chạy `:runClient` hoặc profile FPS/GPU để đối chiếu kết quả thực tế phải dùng đúng cấu hình môi trường thực của người dùng (tránh chạy `1280×720` làm lệch chi phí pixel, đặc biệt với `DistortionPipeline` và `copyTextureToTexture`):

- **Độ phân giải render bắt buộc `1920×1080`:** Khởi chạy với kích thước framebuffer **`1920×1080`** (`--width 1920 --height 1080` hoặc mở cửa sổ đủ `1920×1080`). **Không bắt buộc** bật `fullscreen:true` trong `options.txt` (giữ `fullscreen:false` vẫn hợp lệ miễn kích thước render thực tế là `1920×1080`). Không lấy số đo `1280×720` làm kết quả so sánh chính thức.
- **GPU & Driver:** Chạy đúng trên **`NVIDIA GeForce RTX 3050 Ti Laptop GPU`** (kiểm tra dòng log `gpu=...` khi khởi chạy; không đo nhầm trên `Intel(R) UHD Graphics`).
- **Thiết lập đồ họa khớp `run/client/options.txt`:** `enableVsync:false`, `maxFps:260`, `renderDistance:16`, `guiScale:1`, `particles:1`, `biomeBlendRadius:0`.
- **Trạng thái Shader Pack:** Mặc định **tắt shader pack** khi đo mốc chuẩn VFX/60 FPS; chỉ bật **Iris / shader pack** ở bài test tương thích chuyên biệt (và phải ghi tên pack + version rõ trong kết quả).
- **Xác minh bắt buộc trong log:** Mọi báo cáo đo FPS / p95 ms từ client thật phải đối chiếu log xác nhận đúng `gpu=NVIDIA GeForce RTX 3050 Ti Laptop GPU`, kích thước framebuffer **`1920×1080`** (`size=1920x1080` / `width=1920 height=1080`) và trạng thái shader pack trước khi kết luận.

## 7. Chuẩn báo cáo kết quả

- Chỉ khẳng định kết quả từ lệnh đã chạy và file đã đọc thực tế sau lần sửa cuối; tách bạch rõ phần đã kiểm bằng build/unit test offline với phần chưa chạy client/GPU/Iris thật.
- Mọi kết quả đo hiệu năng client/GPU phải ghi kèm độ phân giải thực tế (`1920×1080`), tên GPU và trạng thái shader pack (có thể ghi thêm trạng thái fullscreen/cửa sổ); nếu số đo trước đó chạy ở `1280×720` thì phải ghi rõ là kết quả `1280×720` cũ, không tương đương `1920×1080`.
