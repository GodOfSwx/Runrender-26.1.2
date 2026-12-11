# RunRender — Tính năng & Hướng dẫn lệnh

Tài liệu tra cứu trực tiếp các hệ thống hiện có và cú pháp lệnh trong **RunRender** (Minecraft `26.1.2`, NeoForge `26.1.2.130`).

---

## 1. Tính năng hiện có

### 1.1 VFX Engine (`:core` + `:runtime` client)
- **Định dạng VDF v2:** Schema tại `docs/schemas/runrender-vdf.schema.json`. Nạp tự động từ `assets/<namespace>/vdf/**/*.vdf.json` (hỗ trợ thư mục con; nạp lại bằng `F3+T`).
- **Mô phỏng 120 Hz + nội suy mượt:** `VfxPlayback` chia mỗi tick `0.05s` thành 6 substep (`MIN_VFX_FPS = 120`), nội suy liên tục theo `partialTick`, xoay 3D bằng quaternion SLERP (`FrameInterpolator.slerpBasis`).
- **Các loại hình học 3D:**
  - `MESH`: Nạp Wavefront `.obj` tĩnh trên GPU VBO (`GpuMeshCache`, Blinn-Phong + Fresnel rim + `uvScroll` + dissolve theo chiều cao `dissolveOverLife` / `dissolveEdgeWidth` / `dissolveEdgeColor` / `dissolveScale` + fallback vanilla neo chân cố định) hoặc primitive tích hợp (`CUBE`, `PYRAMID`, `SPHERE`, `CONE`, `CYLINDER`, `TORUS`, `ARC_BLADE`, `RING_SHELL`).
  - `VOLUME`: Ray-marching 3D per-pixel trên GPU (`VolumeRaymarchPipeline`, tự chuyển Full-Res ↔ Half-Res theo độ phủ màn hình có hysteresis `18% / 12%`, lọc 4-tap `texelFetch` depth-aware bilateral, cắt biên giải tích/SDF). Hỗ trợ 9 hình khối: `SPHERE`, `CYLINDER`, `BOX`, `PLUME`, `FUNNEL`, `TORUS`, `GALAXY`, `SHOCK_SHELL`, `AURA`. Tự fallback sang CPU `VolumeSlicer` (cấp phát lười khi cần) khi dùng Iris/shader pack hoặc `/vdf shaders vanilla`.
  - `RIBBON`: Dải/ống 3D (`facing: TUBE`, `CROSS`, `SURFACE`, `ELEMENT`, `CAMERA`) với làm mượt spline sau nội suy (`RibbonSpline`), hỗ trợ `style` (`AUTO`, `SLASH`, `WIND`, `FLOW`, `BEAM`), `tubeSides`, `subdivisions`, `uvScroll`, `twist`, `edgeSoftness`, `widthOverLife`, `colorOverLife`.
  - `ARC`: Tia điện 3D phân nhánh (`SPHERE`, `CYLINDER`, `CONE`, `AXIAL`, `RADIAL`, `surfaceFollow`, đổ nhiệt lõi trắng-xanh).
  - `DISTORTION`: Vòng sóng khúc xạ framebuffer (`DistortionPipeline`, tán sắc R/G/B).
  - `PARTICLE`: Hệ hạt 3D mesh/sprite hỗ trợ `vortex`, `bounce` (nảy địa hình & mặt block), `terrainTint`, `terrainTexture`, `trail`.
  - `PLANE`, `RADIAL`, `BEAM`, `BILLBOARD` (chỉ nên dùng cho chi tiết phụ trợ nhỏ).
- **Ngân sách đồng bộ (`SyncedVfxBudget`):** Giới hạn số VFX đồng bộ từ server hoạt động đồng thời và số lượng tạo mới mỗi tick, ưu tiên theo khoảng cách và độ quan trọng.
- **Hiệu ứng gắn thế giới & thực thể (0 custom shader):**
  - **Ground Decal bám địa hình (`0.5×0.5`):** Ôm sát bậc thang, slab và mặt đứng (`crater`, `rune`, `frost`).
  - **3D Block Debris:** Mảnh vỡ 6 mặt lấy trực tiếp texture block tại điểm va chạm, mô phỏng nảy 120 Hz.
  - **Dynamic Light Pool:** Vùng sáng mềm chiếu xuống mặt đất cho VFX phát sáng.
  - **Weapon Swing Trail & Entity Tether:** Vệt chém 3D 120 Hz bám tay (`slash`, `reverse`, `thrust`) và dây nối 2 thực thể (`chain`, `lightning`, `bind`).
  - **Entity Status Overlay:** Lớp phủ trạng thái bám trực tiếp lên xương/model mob & người chơi (`BURN`, `FROST`, `SHOCK`, `POISON`, `SHIELD`, `CURSE`).
  - **Camera & Screen Feedback:** Camera trauma shake theo khoảng cách, Screen Juice (Vignette + Impact Flash, tắt/bật bằng `/vdf juice`).
- **Tương thích Shader Pack / Iris:** `ShaderPackCompat` tự phát hiện Iris đang chạy shader pack để chuyển sang nhánh render vanilla, hoặc ép chế độ qua `/vdf shaders`.

### 1.2 Skill Engine (`:engine` + `:runtime` server)
- **Định nghĩa data-driven v2:** Schema tại `docs/schemas/runrender-skill.schema.json`. Nạp từ datapack `data/<namespace>/skills/*.json`, `skill_passives/*.json`, `skill_reactions/*.json` và cấu hình `skill_engine.json`.
- **Cơ chế thi triển:** Hỗ trợ tap/hold charge, đa stage (`stages[]`), chuyển stage theo `on_hit` / `on_kill` / `on_block_hit` / `on_ground_hover` / `on_expire` (hỗ trợ nhánh có điều kiện `when` đánh giá từ đầu đến cuối), combo nhiều bước kèm input buffer, `TOGGLE` chạy nền, `CHANNEL` giữ liên tục, recast window (chỉ tiêu lượt khi thi triển thành công, hoàn năng lượng nếu thất bại), charge stack.
- **Mở rộng stage:**
  - `spawn_pattern.count`: số nguyên `1..32` hoặc biểu thức động (`charge_ratio`, `caster.stacks(...)`, `nearby_targets`, `nearby_radius`).
  - `clone_self`: tự tách bản sao theo `every_distance` / `every_ticks` (áp dụng cho `STRAIGHT`, `GRAVITY`, `ARC`, `TERRAIN_FOLLOW`, tùy chọn `split_vfx_asset`).
  - `caster_echo`: phân thân ở cấp skill (`REPEAT_STRIKE` đánh bồi, `SUPPORT_HEAL` hồi máu trong tầm; tối đa 1 phân thân/người chơi).
- **Quỹ đạo & dò mục tiêu:** `STRAIGHT`, `GRAVITY` (có `hover_height` / `stop_at_hover`), `ARC_BEZIER`, `TERRAIN_FOLLOW`, `ORBIT`, `STATIONARY`, `CASTER_ATTACHED`, `LINKED_TETHER`; xuyên mục tiêu (`pierce_entities`, `rehit_on_reentry`), nảy block (`max_bounces`), dẫn đường (`homing`), chọn mục tiêu top-k bằng heap tái sử dụng (`TargetSelector`), lập chỉ mục tương tác stage theo dimension (`StagePairIndex`).
- **Chiến đấu & trạng thái:** Sát thương, hồi máu, khiên hấp thụ, đẩy/kéo/hất, tường chặn, miễn sát thương có điều kiện (`damage_immunity`: `on_cast`, `on_incoming_hit`, `always_active`, `energy_per_damage`), hệ thống status (`STUN`, `SILENCE`, `ROOT`, DoT, modifier), passive theo hook (`ON_HIT`, `ON_KILL`, `ON_OVERKILL`...), status reaction.
- **Animation nhân vật tùy chọn (PAL):** Block `animation` trong skill JSON (`windup`, `active`, `cancel_on_interrupt`) đồng bộ qua `SkillPosePayload`. Tự kích hoạt khi cài **Player Animation Library** (tùy chọn, không bắt buộc; no-op an toàn khi không cài). Clip đặt trong resource pack `assets/<namespace>/player_animations/*.json`.
- **An toàn nạp catalog & giới hạn:** Reload nguyên tử (giữ nguyên catalog đang chạy nếu có lỗi, từ chối trùng ID skill); giới hạn tối đa `1 MiB`/file, `16 MiB` tổng JSON, `4.096` tài nguyên, chuỗi `extends` sâu tối đa `32`, tối đa `256` skill chơi được đồng bộ tới client (ID và display name tối đa 128 đơn vị UTF-16).
- **HUD, Aim Preview & Vòng kỹ năng ghim:** Skill Dock + Passive strip, chỉ báo ngắm địa hình, Skill Wheel (`G`) có mục ghim **★** (tối đa 8 skill, `F` hoặc chuột giữa để ghim/bỏ ghim, `Tab` chuyển mục, `PgUp`/`PgDn` chuyển trang, lưu cục bộ tại `config/runrender-wheel-favorites.txt`).

### 1.3 Công cụ phát triển, Linter & Profiling
- **VFX Workbench (`F8` hoặc `/vdf ui`):** Danh sách VFX (có tìm kiếm & ghim), phát tại chỗ hoặc gắn lên người chơi, marker tọa độ, scrubber tua/dừng, khóa/lặp phase, chỉnh transform (`dx, dy, dz, yaw`), màn hình chỉnh tham số (`VdfParameterScreen`) hỗ trợ so sánh **Preset A/B** ở cùng phase và mốc thời gian.
- **Perf HUD (`/vdf perf`):** Đo FPS, thời gian CPU (`tick`, `extract/submit`, `draw`), GPU pass timestamp (`gpu_mesh`, `distortion`) và thống kê cấp phát heap trên từng stage.
- **Offline Pack Linter (`:packlint`):** Kiểm tra lỗi cú pháp skill/VDF và liên kết skill ↔ VDF mà không cần mở Minecraft (`.\gradlew.bat :packlint:lintRunRenderPack "-PpackDir=<thư mục>"`).

---

## 2. Phím tắt mặc định

| Phím | Chức năng |
|---|---|
| `F8` | Mở / đóng VFX Workbench |
| `K` | Thi triển / giữ tụ lực skill đang chọn |
| `G` | Mở Vòng Chọn Skill (`Tab` đổi mục `★`/`Tất cả`, `F` hoặc chuột giữa ghim/bỏ ghim, `PgUp`/`PgDn` đổi trang) |
| `F3 + T` | Nạp lại tài nguyên VDF (client) |

---

## 3. Hướng dẫn lệnh chi tiết

### 3.1 Lệnh `/vdf` (Client — xem trước & chẩn đoán cục bộ)

| Lệnh | Mô tả |
|---|---|
| `/vdf play <effect>` | Phát thử VFX trước mặt người chơi |
| `/vdf phase <effect> <phaseId>` | Phát cô lập đúng 1 phase của VFX |
| `/vdf signal <name>` | Gửi signal tới toàn bộ VFX preview đang chạy cục bộ |
| `/vdf ui` | Mở VFX Workbench |
| `/vdf stop` | Dừng toàn bộ VFX preview cục bộ |
| `/vdf stop <id>` | Dừng 1 VFX preview theo ID |
| `/vdf perf [on\|off\|reset]` | Bật, tắt, chuyển đổi hoặc reset bộ đếm Perf HUD |
| `/vdf preview [on\|off\|toggle]` | Bật/tắt chế độ luôn hiển thị chỉ báo ngắm (không cần giữ tụ lực) |
| `/vdf shaders [auto\|gpu\|vanilla]` | Xem hoặc ép chế độ pipeline shader (`auto`: tự phát hiện Iris, `gpu`: ép custom shader, `vanilla`: ép fallback vanilla) |
| `/vdf juice [on\|off\|toggle]` | Bật/tắt hiệu ứng màn hình Vignette & Impact Flash |

### 3.2 Lệnh `/vfx` (Server — đồng bộ tới mọi người chơi gần đó, yêu cầu quyền GM / OP cấp 2)

| Lệnh | Mô tả |
|---|---|
| `/vfx spawn <effect> [phase]` | Triệu hồi VFX tại vị trí trước mặt (tùy chọn cô lập 1 `phase`) |
| `/vfx attach <target> <effect> [eyes\|hand\|offhand]` | Gắn VFX theo thực thể (mặc định bám chân/thân; hỗ trợ neo `eyes`, `hand`, `offhand`) |
| `/vfx decal <radius> [crater\|rune\|frost]` | Tạo Ground Decal bám địa hình & bậc thang (`radius`: `0.5..8.0`, mặc định `crater`; alias: `arcane`, `ice`) |
| `/vfx debris <radius> <count>` | Bắn mảnh vỡ block 3D thật tại chỗ (`radius`: `0.5..6.0`, `count`: `1..48`) |
| `/vfx tether <source> <target> [chain\|lightning\|bind]` | Tạo dây năng lượng 3D động nối 2 thực thể (`chain` mặc định; alias: `arc`/`shock`, `arcane`/`helix`) |
| `/vfx trail [target] [slash\|reverse\|thrust] [duration]` | Tạo vệt chém vũ khí 3D (`duration`: `0.15..4.0` giây, mặc định `0.65`; alias: `rev`/`back`, `stab`) |
| `/vfx signal <name>` | Gửi signal tới toàn bộ VFX đồng bộ đang hoạt động |
| `/vfx param <id> <name> <value>` | Đổi tham số số thực cho VFX đồng bộ theo `id` |
| `/vfx stop [id]` | Dừng 1 VFX đồng bộ theo `id`, hoặc dừng tất cả nếu bỏ trống |

### 3.3 Lệnh `/skill` (Server — quản lý & kiểm thử skill datapack)

| Lệnh | Quyền | Mô tả |
|---|---|---|
| `/skill list` | Mọi người chơi | Liệt kê tất cả skill đã nạp kèm cooldown, năng lượng, sát thương, tầm đánh |
| `/skill inspect [skill]` | Mọi người chơi | Xem chi tiết stage/motion/detector/effects của skill đang chọn hoặc theo ID |
| `/skill select <skill>` | Mọi người chơi | Chọn skill hiện tại |
| `/skill energy get` | Mọi người chơi | Xem năng lượng hiện tại |
| `/skill passive list [target]` | Tự xem / OP cho `target` | Liệt kê passive đang được cấp |
| `/skill cast [skill] [chargeSeconds]` | OP cấp 2 | Thi triển trực tiếp skill đang chọn hoặc theo ID (`chargeSeconds`: `0.0..10.0`, mặc định `0.75`) |
| `/skill trace cast <skill> [chargeSeconds]` | OP cấp 2 | Thi triển thật 1 lần và ghi log trace trên server (tối đa 128 sự kiện / 600 tick, tự xóa sau 1.200 tick) |
| `/skill trace show [page]` | OP cấp 2 | Xem báo cáo trace gần nhất của chính mình (8 sự kiện/trang) |
| `/skill trace clear` | OP cấp 2 | Xóa báo cáo trace hiện tại |
| `/skill energy refill` | OP cấp 2 | Hồi đầy năng lượng ngay lập tức |
| `/skill cooldown reset` | OP cấp 2 | Xóa toàn bộ cooldown và hồi khiên của bản thân |
| `/skill reload` | OP cấp 2 | Nạp lại nguyên tử toàn bộ skill/passive/reaction từ datapack |
| `/skill validate [skill]` | OP cấp 2 | Kiểm tra lỗi/cảnh báo schema của toàn bộ catalog hoặc 1 skill |
| `/skill passive grant <targets> <passive>` | OP cấp 2 | Cấp passive cho người chơi |
| `/skill passive revoke <targets> <passive>` | OP cấp 2 | Thu hồi passive khỏi người chơi |

---

## 4. Vị trí tài nguyên & schema

- **VDF assets (resource pack):** `assets/<namespace>/vdf/**/*.vdf.json` (bản mod không kèm sẵn VDF mẫu).
- **3D `.obj` models (resource pack):** `assets/<namespace>/models/vfx/*.obj`.
- **Player Animations (resource pack, PAL tùy chọn):** `assets/<namespace>/player_animations/*.json`.
- **Custom shaders:** `src/runtime/resources/assets/runrender/shaders/core/` (`distortion`, `gpu_mesh`, `soft_volume`, `volume_raymarch`, `volume_composite`).
- **Skill datapack:** `data/<namespace>/skills/`, `skill_passives/`, `skill_reactions/`, `skill_engine.json` (bản mod không kèm sẵn skill mẫu).
- **JSON Schemas:**
  - `docs/schemas/runrender-vdf.schema.json`
  - `docs/schemas/runrender-skill.schema.json`
