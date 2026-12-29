# RunRender (Minecraft 26.1.2)

Mod VFX 3D (VDF v2) và Skill Engine (schema v2) cho Minecraft Java `26.1.2` (NeoForge `26.1.2.130`, ModDevGradle `2.0.149`, Gradle `9.2.1`, Java `25`).

## Cấu trúc dự án

- `src/core` (`:core`): Mô phỏng VDF v2, toán học, phase, snapshot và nội suy thuần JVM.
- `src/engine` (`:engine`): Định nghĩa và luật gameplay skill thuần JVM (`schema_version: 2`).
- `src/runtime` thuộc project Gradle gốc, tích hợp NeoForge/Minecraft, mạng, lệnh, HUD, Workbench, renderer và Player Animation Library tùy chọn.
- `src/shared` chứa logic kiểm tra liên kết giữa skill và VDF dùng chung cho client và PackLint.
- `packlint` (`:packlint`): Linter offline cho datapack/resource pack skill và VDF (không cần khởi chạy Minecraft).
- `docs/schemas/`: JSON Schema cho VDF (`runrender-vdf.schema.json`) và Skill (`runrender-skill.schema.json`).
- `docs/FEATURES-AND-COMMANDS.md`: Danh sách tính năng, phím tắt, giới hạn catalog và cú pháp chi tiết `/vdf`, `/vfx`, `/skill`.
- `run/client`: World, log và cấu hình client dev. `build/libs`: JAR build đầu ra.

## Lệnh build & kiểm tra

Chạy từ thư mục gốc bằng Gradle Wrapper với JDK 25:

```powershell
.\gradlew.bat :build --offline --no-daemon --console=plain --max-workers=1 --rerun-tasks
.\gradlew.bat -I src/integrationTest/immunity.gradle :runGameTestServer --offline --no-daemon --no-build-cache --console=plain --max-workers=1 --rerun-tasks
.\gradlew.bat :packlint:lintRunRenderPack "-PpackDir=D:\packs\my-pack"
.\gradlew.bat :runClient
```

`:build` chạy kiểm tra runtime, core, engine và PackLint. GameTest chạy riêng. Khi bỏ qua `-PpackDir`, PackLint kiểm tra pack tích hợp tại `src/integrationTest/pack` và in đường dẫn đã chọn. Để kiểm tra nội dung của bạn, truyền đường dẫn thư mục đã giải nén chứa `data/` và `assets/`.

## Tài nguyên & thao tác nhanh

- **Bản mod sạch (engine-only):** Không kèm sẵn skill mẫu, VDF mẫu, model `.obj` mẫu hay clip animation mẫu trong JAR. Toàn bộ nội dung được nạp data-driven từ datapack (`data/<namespace>/skills/*.json`) và resource pack (`assets/<namespace>/vdf/**/*.vdf.json`, `assets/<namespace>/models/vfx/*.obj`, `assets/<namespace>/player_animations/*.json`).
- **Thao tác nhanh trong game:**
  - `F8` mở VFX Workbench. Chọn VFX bên phải, tua trên thanh dưới và dùng **Thông số** để bật/tắt Perf HUD. Nút **A/B** ở đầu bảng VFX mở trình chỉnh tham số khi hiệu ứng có hỗ trợ.
  - `G`: Mở Vòng Chọn Skill (hỗ trợ mục ghim `★` tối đa 8 kỹ năng, lưu tại client).
  - `K`: Thi triển / giữ tụ lực skill đang chọn.
  - `F3+T`: Nạp lại resource pack, gồm VDF và texture PNG. Sau khi sửa PNG, dùng `F3+T`; nút **Tải** trong Workbench không cập nhật texture đã nạp.
  - `/vdf`: `play`, `phase`, `signal`, `ui`, `stop`, `perf`, `preview`, `shaders <auto|gpu|vanilla>`, `juice <on|off|toggle>`.
  - `/vfx`: `spawn`, `attach`, `decal`, `debris`, `tether`, `trail`, `signal`, `param`, `stop`.
  - `/skill`: `list`, `inspect`, `reload`, `validate`, `select`, `cast`, `trace`, `energy`, `cooldown`, `passive`.
