# RunRender (Minecraft 26.1.2)

Mod VFX 3D (VDF v2) và Skill Engine (schema v2) cho Minecraft Java `26.1.2` (NeoForge `26.1.2.130`, ModDevGradle `2.0.149`, Gradle `9.2.1`, Java `25`).

## Cấu trúc dự án

- `src/core` (`:core`): Mô phỏng VDF v2, toán học, phase, snapshot và nội suy thuần JVM.
- `src/engine` (`:engine`): Định nghĩa và luật gameplay skill thuần JVM (`schema_version: 2`).
- `src/runtime` (`:runtime`): Tích hợp NeoForge/Minecraft (mạng, lệnh, HUD, Workbench UI, renderer GPU/vanilla, điều phối server).
- `docs/schemas/`: JSON Schema cho VDF (`runrender-vdf.schema.json`) và Skill (`runrender-skill.schema.json`).
- `docs/FEATURES-AND-COMMANDS.md`: Danh sách tính năng, phím tắt và cú pháp chi tiết `/vdf`, `/vfx`, `/skill`.
- `run/client`: World, log và cấu hình client dev. `build/libs`: JAR build đầu ra.

## Lệnh build & kiểm tra

Mở dự án bằng Gradle Wrapper với JDK 25:

```powershell
.\gradlew.bat :core:check :engine:check :build --offline --no-daemon --console=plain --max-workers=1 --rerun-tasks
.\gradlew.bat -I src/integrationTest/immunity.gradle :runGameTestServer --offline --no-daemon --console=plain --max-workers=1
.\gradlew.bat :runClient
```

## Tài nguyên mặc định & lệnh trong game

- **VFX sẵn có (`assets/runrender/vdf/nebula_vortex/`):**
  - `/vdf play runrender:nebula_vortex/galaxy`
  - `/vdf play runrender:nebula_vortex/vortex_ring`
  - `/vdf play runrender:nebula_vortex/supernova_shell`
- **Skill mặc định:** Không kèm sẵn skill mẫu (`data/runrender/skills/` để trống cho datapack tự định nghĩa theo `docs/schemas/runrender-skill.schema.json`).
- **Thao tác nhanh:**
  - `F8`: Mở VFX Workbench.
  - `F3+T`: Nạp lại tài nguyên VDF.
  - `/vdf`: `play`, `phase`, `signal`, `ui`, `stop`, `perf`, `shaders <auto|gpu|vanilla>`, `juice <on|off|toggle>`.
  - `/vfx`: `spawn`, `attach`, `decal`, `debris`, `tether`, `trail`, `signal`, `param`, `stop`.
  - `/skill`: `list`, `inspect`, `reload`, `validate`, `select`, `cast`, `energy`, `cooldown`, `passive`.
