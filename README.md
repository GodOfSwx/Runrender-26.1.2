# RunRender (Minecraft 26.1.2)

Mod VFX 3D (VDF v2) và Skill Engine (schema v2) cho Minecraft Java `26.1.2` (NeoForge `26.1.2.130`, ModDevGradle `2.0.149`, Gradle `9.2.1`, Java `25`).

## Cấu trúc dự án

- `src/core` (`:core`): Mô phỏng VDF v2, toán học, phase, snapshot và nội suy thuần JVM.
- `src/engine` (`:engine`): Định nghĩa và luật gameplay skill thuần JVM (`schema_version: 2`).
- `src/runtime` (`:runtime`): Tích hợp NeoForge/Minecraft (mạng, lệnh, HUD, Workbench UI, renderer GPU/vanilla, điều phối server).
- `packlint` (`:packlint`): Linter offline cho datapack skill và VDF (không cần khởi chạy Minecraft).
- `docs/schemas/`: JSON Schema cho VDF (`runrender-vdf.schema.json`) và Skill (`runrender-skill.schema.json`).
- `docs/FEATURES-AND-COMMANDS.md`: Danh sách tính năng, phím tắt và cú pháp chi tiết `/vdf`, `/vfx`, `/skill`.
- `docs/stage-expansion.md`, `docs/skill-trace.md`, `docs/astra-vfx-showcase.md`, `docs/workbench-presets.md`, `docs/skill-wheel-favorites.md`, `docs/catalog-limits.md`: Tài liệu chuyên đề và datapack mẫu tùy chọn.
- `run/client`: World, log và cấu hình client dev. `build/libs`: JAR build đầu ra.

## Lệnh build & kiểm tra

Mở dự án bằng Gradle Wrapper với JDK 25:

```powershell
.\gradlew.bat :core:check :engine:check :packlint:check :build --offline --no-daemon --console=plain --max-workers=1 --rerun-tasks
.\gradlew.bat -I src/integrationTest/immunity.gradle :runGameTestServer --offline --no-daemon --console=plain --max-workers=1
.\gradlew.bat :packlint:lintRunRenderPack "-PpackDir=D:\packs\my-pack"
.\gradlew.bat :packlint:lintStageExpansionExamples
.\gradlew.bat :runClient
```

## Tài nguyên mặc định & lệnh trong game

- **VFX sẵn có (`assets/runrender/vdf/`):**
  - `nebula_vortex/`: `runrender:nebula_vortex/galaxy`, `runrender:nebula_vortex/vortex_ring`, `runrender:nebula_vortex/supernova_shell`
  - `arc_test/`: `runrender:arc_test/sky_strike`, `runrender:arc_test/tesla_orb`, `runrender:arc_test/chain_burst`
  - Showcase tùy chọn: `runrender:astra_prism_ricochet`, `runrender:astra_aegis_guard`, `runrender:astra_aegis_counter`, `runrender:sundial_tide`, `runrender:sundial_pulse`
- **Skill mặc định:** Không kèm sẵn skill trong `data/runrender/skills/`; datapack mẫu đặt riêng tại `docs/examples/astra-showcase/` và `docs/examples/stage-expansion/`.
- **Thao tác nhanh:**
  - `F8`: Mở VFX Workbench (hỗ trợ Preset A/B trong màn hình tham số).
  - `F3+T`: Nạp lại tài nguyên VDF.
  - `/vdf`: `play`, `phase`, `signal`, `ui`, `stop`, `perf`, `shaders <auto|gpu|vanilla>`, `juice <on|off|toggle>`.
  - `/vfx`: `spawn`, `attach`, `decal`, `debris`, `tether`, `trail`, `signal`, `param`, `stop`.
  - `/skill`: `list`, `inspect`, `reload`, `validate`, `select`, `cast`, `trace`, `energy`, `cooldown`, `passive` (chi tiết trace một lần cast tại [docs/skill-trace.md](docs/skill-trace.md)).
