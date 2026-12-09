# RunRender — Đánh giá kiến trúc & điểm cần cải thiện

**Phiên bản:** 0.6.0-java25 · **Minecraft** 26.1.2 · **NeoForge** 26.1.2.130 · **Java** 25
**Ngày:** 2026-12-06

---

## 0. Trạng thái xác minh

| Hạng mục | Lệnh | Kết quả |
|---|---|---|
| `:core:check` (boundary + zero-alloc + coverage) | `.\gradlew.bat :core:check --offline` | BUILD SUCCESSFUL |
| `:engine:check` | `.\gradlew.bat :engine:check --offline` | BUILD SUCCESSFUL |
| `:test` (runtime) | `.\gradlew.bat :test --offline` | BUILD SUCCESSFUL |
| Toàn bộ, chạy lại cưỡng bức | `.\gradlew.bat :core:check :engine:check :test --rerun-tasks` | BUILD SUCCESSFUL |

- **157 test / 0 failure / 0 skip** (core 42 · engine 44 · runtime 71).
- Coverage `:core` (JaCoCo): **LINE 88.4 %** (4044/4574), **BRANCH 69.3 %** (1638/2364). Gate hiện tại chỉ chặn LINE ≥ 0.80; BRANCH không được gate.
- **Chưa kiểm chứng:** `:runClient` thật, FPS ≥ 60 @ 1920×1080 trên RTX 3050 Ti, tương thích Iris/shader pack, GameTest trên server NeoForge (`immunity.gradle`, `launch.gradle`). Mọi nhận định về hiệu năng GPU/khung hình dưới đây là **phân tích tĩnh từ mã**, không phải số đo.
- **Lưu ý:** cây nguồn đang được sửa trong lúc phân tích (14:39–14:50 có thay đổi ở `EngineServerRuntime`, `VfxPlayback`, `VfxServerRuntime`, `VfxPayloads`, `EnginePayloads`, `ClientVfxManager`, `SkillAimQueries`, `EngineTelegraphRenderer`, và 2 file mới `api/CastOriginResolver.java`, `api/EntityVfxFit.java`). Số liệu dưới đây lấy từ lần chạy lại cuối cùng sau các sửa đổi đó.

---

## 1. Kiến trúc tổng thể

### 1.1 Phân tầng

```
:Gradle
  :core     (35 file · 7.058 dòng)  — JVM thuần: VDF, toán, phase, snapshot, nội suy
  :engine   (30 file · 4.232 dòng)  — JVM thuần: luật skill
  :runtime  (37 file · 13.276 dòng) — NeoForge/Minecraft
```

Luồng phụ thuộc **một chiều và được cưỡng chế bằng build** (chỉ ở `:core`):

```
model ─────────────► (không phụ thuộc gì)
definition ──► model
presentation ──► model
simulation ──► model, presentation
playback ──► model, presentation, simulation

engine   ──► (không phụ thuộc MC, :core, :runtime)
runtime  ──► core, engine, Minecraft, NeoForge
```

### 1.2 Điểm mạnh thực sự (có bằng chứng)

1. **`verifyCoreBoundary` kiểm cả bytecode, không chỉ source.** `core/build.gradle:100-123` mở JAR/class dir của runtime classpath và chặn `net/minecraft/`, `org/lwjgl/`, `org/joml/`, `com/mojang/`, `dev/runrender/runtime`. Đây là mức mạnh hơn "grep import" thông thường — nó bắt được transitive dependency kéo LWJGL vào.
2. **Zero-allocation không phải khẩu hiệu.** `CoreNextZeroAllocationTest` đo bằng `ThreadMXBean.getThreadAllocatedBytes` và assert **đúng 0 byte** cho `tick` / `sample` / `slice`, ở 20 Hz, 60 Hz và 120 Hz, sau 5 vòng warmup. Đây là loại test hiếm và đúng cách.
3. **`SkillSession.tick` warp thời gian đúng.** Clamp bước tới biên phase kế tiếp, tới input đã lên lịch, và loop lại khi transition xảy ra giữa bước, có guard `transitionsAtSameTime > phases.size()`. `SkillPlaybackTest` chứng minh `tick(0.75) == tick(0.60) + tick(0.15)` — đúng thuộc tính khiến substep 120 Hz tất định dưới tick 20 TPS.
4. **Bộ ba định danh hạt `(poolIndex, epoch, phaseVisit)`** (`ParticleBuffer`). `poolIndex` một mình không an toàn vì slot được tái sử dụng; `epoch` tăng mỗi lần cấp phát nên lịch sử không bị "nhoè" sang hạt khác. Đây là quyết định thiết kế tốt nhất trong module.
5. **`ProjectileKinematics`** là class chắc nhất của `:engine`: chuẩn hoá hướng, sweep theo từng tick có tính quãng đường, bounce tiêu thụ nốt quãng còn lại trong cùng tick, bookkeeping xuyên + re-entry, terminal `UNLOADED` khi chunk chưa load.
6. **`SweptSphere.firstHit`** giải chính xác sphere–AABB bằng hai lần bisection 22 bước trên hàm khoảng cách bình phương — không có false positive kiểu "hộp phồng".
7. **`Orientation.alignBasisShortestArc`** xử lý đúng trường hợp gần đối cực bằng phép quay hai chặng + tái trực giao hoá.
8. **`CombatTriggerGate`** cài đặt re-entry guard + ICD theo `(actor, triggerId)` và có test khẳng định phải gọi `end()` trong `finally`. Runtime tôn trọng ở cả 5 call site.
9. **Datapack loader `SkillJsonReader`** có `schema_version` gate, `onlyKeysIn` trên 10 block con, parse tick bằng `BigDecimal.intValueExact` (chặn `2.9` thành `2`).
10. **Handoff netty → main thread đúng ở mọi payload** (`ctx.enqueueWork`), không có chỗ nào mutate state client/server từ netty thread.

### 1.3 Điểm yếu mang tính kiến trúc

1. **Bất đối xứng cưỡng chế giữa các module.** `:core` có `-Xlint:all -Werror` + boundary + JaCoCo; `:engine` **không có gì** — invariant "engine không phụ thuộc Minecraft/`:core`/`:runtime`" chỉ là comment. Một `import net.minecraft.world.phys.Vec3;` trong `rules/` sẽ compile và qua CI.
2. **`:runtime` là tập hợp static singleton nối bằng event bus.** 11 class `@EventBusSubscriber`, 52 `@SubscribeEvent`, không DI, không lifecycle object. Hệ quả trực tiếp: `EngineServerRuntime` phình thành god class và **không thể unit-test**.
3. **`EngineServerState` package-private nhưng expose collection mutable thô** (`Map`/`List`), nên 13 trách nhiệm trong `EngineServerRuntime` đều có thể phá state của nhau.
4. **Ba quy ước hết hạn trộn lẫn trong `:engine`**: cooldown `ready <= now` (hết tại `ready`), recast `now > expires` (còn hiệu lực *tại* `expires`), immunity `tick < end` (hết tại `end`), status `now >= expires` (hết tại `expires`), pulse `now >= endExclusive`. Mỗi cái tự nó hợp lý; cùng nhau thì bảo đảm mọi điểm nối đều có tranh cãi off-by-one.
5. **`simulation` phụ thuộc `presentation` và ghi trực tiếp vào SoA buffer.** Đây là điều kiện để zero-alloc khả thi, nhưng "presentation" không còn là tầng trình bày — nó là wire format mutable dùng chung, mang cả state mô phỏng (`age`, `duration`, `spinAngle`) lẫn state render trong cùng một hàng.

### 1.4 Số liệu

| Module | File (prod) | Dòng (prod) | Dòng code | File test | Dòng test | @Test |
|---|---:|---:|---:|---:|---:|---:|
| `:core` | 35 | 7.058 | 6.447 | 7 | 2.361 | 42 |
| `:engine` | 30 | 4.232 | 3.831 | 11 | 1.328 | 44 |
| `:runtime` | 37 | 13.276 | 12.012 | 18 | 3.370 | 71 |
| **Tổng** | **102** | **24.566** | **22.290** | **36** | **7.059** | **157** |

Tỉ lệ test/prod: core 0.33 · engine 0.31 · runtime 0.25.

**Class lớn nhất `:runtime`:** `EngineServerRuntime` 2.581 · `VfxPlayback` 1.159 · `VfxGeometry` 1.150 · `VdfWorkbenchScreen` 823 · `ClientVfxManager` 725 · `ObjMesh` 635 · `VfxPerfMonitor` 588 · `SkillAimQueries` 488 · `GpuMeshCache` 474 · `VfxServerRuntime` 468.

**Class lớn nhất `:core`:** `ParticleSimulator` 784 · `VdfJsonReader` 673 · `ArcGenerator` 519 · `SkillSession` 502 · `SkillSimulator` 433 · `VolumeSlicer` 421 · `FrameInterpolator` 400.

**Class lớn nhất `:engine`:** `SkillSpec` 613 · `SkillJsonReader` 602 · `StatusTracker` 251 · `ProjectileKinematics` 245 · `DamageImmunityTracker` 214 · `NormalWallFrame` 199.

---

## 2. Module `:runtime`

### 2.1 Tính năng

**Điều phối gameplay (server-authoritative).** 8 archetype, mỗi loại có launcher + stepper theo tick + đường sát thương chung:

| Archetype | Launch | Per-tick | Ghi chú |
|---|---|---|---|
| `CHARGED_PROJECTILE` | `launchProjectile` | bước + barrier intercept | muzzle sweep chống tự trúng, bounce, re-entry bypass hurt-cooldown |
| `BEAM` | `launchBeam` | re-trace độ dài mỗi tick | AoE theo đoạn + knockback |
| `SWEEP` | `launchSweep` | `resolveSweep` trễ | cone scoring + LOS + `maxTargets` |
| `AREA_PULL` | `launchAreaPull` | hút mỗi tick + pop cuối | falloff theo khoảng cách |
| `ELECTRIC_ORB` | `launchElectricOrb` | substep 0.25 block | chain lightning BFS |
| `ZONE` | `launchZone` | three-beat envelope | damage + pull, recast → detonate |
| `BARRIER` | `launchBarrier` | discard projectile + repel | recast → shatter |
| `TETHER` | `launchTether` | range break + pulse | recast → yank |

**Mạng.** 8 payload, version `"10"`. Phân hướng đúng: mọi ý định gameplay là `playToServer`, mọi kết quả thẩm quyền là `playToClient`.

**HUD & telegraph.** `EngineHudLayer` (176×44: slot, tên, charge bar, cooldown, pips, energy, feedback), `EngineTelegraphRenderer` (tube strip world-space, radial ring, ground outline sample theo frame, wireframe barrier 3D, reticle chiếu screen-space, route đạn nảy) — dùng **cùng** `SkillAimQueries` với server.

**Workbench.** `VdfWorkbenchScreen` 823 dòng: drawer VDF top-right (search/filter/pin/status), pill trạng thái top-left, dock 58 px (phase, signal, scrubber, transport), popover transform 4 slider. `VdfParameterScreen` sửa từng `ParamSpec`.

**Render.** 7 custom `RenderPipeline` + GLSL (`position_color` ×4, `ENTITY_EMISSIVE` ×2, `gpu_mesh` ×3, `distortion`) song song với `RenderTypes` vanilla làm fallback. `GpuMeshCache` upload VBO/IBO bất biến qua `MemoryUtil`, cache theo `IdentityHashMap<ObjMesh, GpuMesh>`, render mọi instance trong **một** `RenderPass`. `DistortionPipeline` snapshot framebuffer → khúc xạ tán sắc R/G/B (1.12/1.0/0.88) trong fragment shader.

**Perf monitor.** `VfxPerfMonitor` đo CPU từng stage, byte cấp phát theo thread, GL timestamp query ring 64 slot theo frame-seq + epoch, EMA + p95 trên cửa sổ 120 mẫu.

### 2.2 Phát hiện

#### R‑C1 (CRITICAL) — `Identifier.parse` không validate, gọi từ trong `onServerTick`

23 chỗ `Identifier.parse(...)` trong `EngineServerRuntime` nhận chuỗi từ datapack JSON. Nhiều chỗ chạy **giữa** tick: `stepZone` (VFX pulse, dòng 1425), `stepBarrier` (block cue 1541), `stepTether` (break 1609 / pulse 1631), detonation VFX (2041), reaction VFX (2400).

Gốc rễ: `:engine` lưu hơn 15 trường asset ID dưới dạng `String` (`SkillSpec.VfxBinding.asset`, `ZoneSpec.pulseVfxAsset`, `BarrierSpec.blockVfxAsset/shatterVfxAsset`, `TetherSpec.*`, `StatusSpec.Entry.vfxAsset`, `ElectricOrbSpec.*`, `DetonateRule.vfxAsset`…). Chỉ một nhánh được validate: `DamageImmunity.optionalAssetId` dùng regex `ASSET_ID` — và hàm này **không được gọi cho `blockVfxAsset` của `BlockReaction`**.

`onServerTick` có **0** `try/catch` trong ~230 dòng. Hệ quả: datapack có `"pulse_vfx_asset": "bad id"` → `ResourceLocationException` thoát ra khỏi `ServerTickEvent` → crash server / hỏng world khi save kế tiếp.

**Sửa:** parse một lần lúc load. Đổi các trường sang `Identifier`, validate bằng `tryParse` trong `SkillJsonReader` và loại entry kèm log (theo đúng pattern `VdfException` mà `:core` đã dùng). Bọc từng pha của tick trong `try/catch` (xem R‑C2).

#### R‑C2 (CRITICAL) — Tick server không có fault isolation

`onServerTick` chạy 11 pha trên state mutable, không có xử lý ngoại lệ. Client thì **làm đúng**: `ClientVfxManager.tickMap` catch `RuntimeException` theo từng playback, log, và loại thủ phạm. Server thì một effect lỗi (bad cast từ entity mod, `ConcurrentModificationException` từ list của mod khác, NPE do spec thiếu sub-object) sẽ abort tick cho **tất cả người chơi và mọi archetype**. Tệ hơn: `ActiveZone` hỏng vẫn nằm trong list và ném lại mỗi tick → stall vĩnh viễn thay vì lỗi một lần.

**Sửa:** tách mỗi vòng lặp thành method và bọc `try { stepZones(...); } catch (RuntimeException e) { LOGGER.error(...); st.activeZones.removeIf(z -> !isSane(z)); }`, đúng chính sách drop-and-log của `tickMap`.

#### R‑H1 (HIGH) — `ServerSessionStore` là `WeakHashMap` mà value giữ strong reference tới key

`EngineServerState` chứa `Map<UUID, ServerLevel> statusLevels` và 8 `List<Active*>` với `final ServerLevel level`. `ServerLevel → MinecraftServer`, nên **mọi value giữ key của chính nó strongly reachable**. Javadoc "drops cleanly when a server stops" chỉ đúng nhờ `SESSIONS.remove(server)` tường minh trong `onServerStopping`. Mọi shutdown không êm (crash, kill, IDE stop, GameTest không bắn `ServerStoppingEvent`) sẽ leak nguyên graph + `ServerLevel` + chunk.

Store còn `synchronized` ở **mọi** access trong khi toàn bộ truy cập thật đều ở server thread — contention thuần tuý.

**Sửa:** `IdentityHashMap` + xoá tường minh, hoặc giữ weak key nhưng lưu `WeakReference<S>` để phá chuỗi value→key. Bỏ `synchronized`.

#### R‑H2 (HIGH) — `detachedFallback` được tạo nhưng không bao giờ được xoá

`get(null)` tạo và cache `detachedFallback`; chỉ `remove(null)`/`clear()` xoá được, và **không caller nào truyền `null`**. `onServerStopping` chỉ `remove(server)`. Bất kỳ đường nào chạm `state()` sau shutdown (command xếp hàng, `LivingDamageEvent` muộn, teardown GameTest) sẽ materialize một `EngineServerState` gắn với không server nào, sống tới hết JVM và **dùng chung cho mọi lần lookup null-server sau đó** — hai world khác nhau có thể thấy cùng một pool energy.

**Sửa:** gọi `SESSIONS.remove(null)` trong `onServerStopping`; tốt hơn, cho `state()` trả `null`/ném khi không có server.

#### R‑H3 (HIGH) — `ActiveEntry.history` tăng vô hạn và được serialize toàn bộ vào **mỗi** `Start`

`recordControl` append vào `ArrayList` không cap; gọi cho mọi `signal`, `setParam`, `redirectFlight`, và `signalAll` append cho **tất cả** entry. `toStartPayload()` serialize nguyên list, và `Start.encode` ghi từng phần tử. Decode chỉ chặn bằng `readableBytes` — quá rộng cho phần tử ≥14 byte.

Hệ quả: (a) heap server tăng đơn điệu với effect sống lâu; (b) mỗi người chơi vào vùng nhận packet O(history), nhân theo số effect; (c) client replay toàn bộ trong một frame.

**Sửa:** giữ *hiệu ứng cuối* (signal cuối theo tên + map param cuối) thay vì event log, hoặc cap 64 kèm coalesce `SET_PARAM` theo key; cap `historyCount` bằng hằng số khi decode.

#### R‑H4 (HIGH) — `selectedSkills` không được dọn khi logout

`onPlayerLogout` dọn energy/immunity/triggers/recasts/status/lockedTargets/sentPreviews/holds nhưng **không** `selectedSkills`. Một entry `UUID → String` cho mỗi UUID từng vào server, suốt đời server.

#### R‑H5 (HIGH) — God class `EngineServerRuntime` (2.581 dòng, 13 trách nhiệm)

13 nhóm trách nhiệm tách được: resolve state · dịch input→intent · preflight + thông báo từ chối · 8 launcher · 8 ticker · combat resolve · hit-trigger/detonation · status apply/expire/attribute · immunity gate + reaction · target lock · HUD sync · lifecycle event · 10 nested state record.

Không nhóm nào test được độc lập (không seam, state package-private, toàn static). 25 method `synchronized` tu���n tự hoá truy cập vốn đã single-thread.

**Sửa:** tách `CastCoordinator`, `ArchetypeLaunchers`/`ArchetypeTickers` (mỗi archetype một class sau interface), `CombatResolver`, `DamageImmunityService`, `TargetLockService`, `EngineHudSync`, `EngineSessionLifecycle`. Giữ `EngineServerState` làm aggregate nhưng cho accessor có kiểu (`Zones zones()`) thay vì collection thô. Bỏ `synchronized`.

#### R‑H6 (HIGH) — Workbench UI cấp phát và sort **mỗi frame render**

`VdfWorkbenchScreen.extractRenderState` gọi `filteredEntries()` → `new ArrayList` + filter + `out.sort(...)` mỗi frame. `drawTopLeftStatusPill` gọi `findEntry` → `VdfAssetCatalog.list(...)` → `List.copyOf(ENTRIES.values())` **mỗi frame**. `rowTooltips` cấp phát `Component[]` + `Component.literal` mỗi row mỗi frame. `activeLocalList()` trả `List.copyOf` mỗi `syncDynamicState`.

Với pack 200 asset @260 FPS: ~52k list copy, ~52k sort, ~100k `Component` mỗi giây — đúng lúc người dùng đang profile. Vi phạm trực tiếp quy tắc zero-alloc của AGENTS.md §3.2.

**Sửa:** cache view đã filter+sort, invalidate theo `searchText`/`activeFilter`/`PINNED`/generation của `ENTRIES`; expose `VdfAssetCatalog.entry(Identifier)` O(1); hoist tooltip vào cache.

#### R‑H7 (HIGH) — Reparse catalog VDF chạy đồng bộ trên client main thread

`reloadCatalog` gọi `VdfAssetCatalog.reload(...)` — mở, đọc toàn bộ byte, parse JSON, quét mọi phase tìm volume cho **từng** `.vdf.json`, trong khi giữ monitor `static synchronized`. Cùng đường này chạy khi `F3+T`. Với 31 asset hiện tại là vài ms; với pack vài trăm VDF là đủ để OS báo "not responding", và vì nó do nút UI kích hoạt nên người dùng đọc là crash.

**Sửa:** dùng `SimplePreparableReloadListener` (prepare/apply) như `SkillCatalog` đã làm ở server, hoặc `CompletableFuture` trên worker pool.

#### R‑H8 (HIGH) — Vòng catch-up không cap trong `advanceSynced` (death spiral)

`for (long tick = simulatedServerTick; tick < targetTick && RUNNING; tick++)`, mỗi vòng 6 substep đầy đủ, không cap hiệu `targetTick - simulatedServerTick`. Trần duy nhất là `serverExpiryTick`, mặc định 12 s → tối đa 240 tick × 6 = 1.440 bước mô phỏng trong **một** frame.

Một stall 2 s (kéo cửa sổ, GC, load chunk) khiến frame sau làm hết backlog; với budget 20 ms/frame thì chắc chắn sinh stall thứ hai, backlog lớn dần. Nhiều effect đồng thời thì nhân lên.

**Sửa:** `if (targetTick - simulatedServerTick > MAX_CATCHUP_TICKS) { seekSessionWithSubsteps(...); simulatedTick = targetTick; }` với ngưỡng ~4; đường seek đã có sẵn.

#### R‑H9 (HIGH) — Không có budget vertex/quad cho mỗi effect

`QuadBatch.vertex` double `colors`/`data` không trần; `strip*` double; `gpuMeshDraws`/`distortionDraws` double. Không chỗ nào chặn số vertex/particle/slice trước khi submit. Trần toàn cục duy nhất: `DistortionPipeline.MAX_QUADS = 8192`, `ClientVfxManager.MAX_LOCAL = 16`.

Một VDF dày (grid/slices lớn, emitter rate cao) tạo số quad không giới hạn trong một frame. Vì mảng **không co lại**, một spike làm tăng vĩnh viễn heap retained của playback đó; 16 preview đồng thời là blow-up trực tiếp.

**Sửa:** budget tường minh (ví dụ `MAX_VERTICES_PER_EFFECT = 200_000`) kiểm trong `QuadBatch.vertex`, drop phần dư và đếm `droppedQuads` để `VfxPerfMonitor` hiển thị.

#### R‑M (MEDIUM) — các điểm đáng sửa

- **Trùng lặp thuật toán cột địa hình:** `LevelTerrainSampler.probeHeight` và `SkillAimQueries.sampleTerrainSurfaceY` là hai cài đặt độc lập của cùng thuật toán "leo tìm headroom rồi quét xuống", kể cả `collisionTopOffset` trùng. Telegraph dùng bản 1, cast server dùng bản 2 → nguy cơ lệch preview/cast, đúng lớp bug mà invariant "aim preview phải khớp cast" muốn chặn.
- **Trùng lặp model chiếu sáng mesh:** `VfxGeometry.shadeMeshVertex` (Blinn-Phong + Fresnel + rim) và `gpu_mesh.fsh:35-72` cài đặt lại từng dòng. Máy không có `RenderSystem.tryGetDevice()` sẽ trông khác máy có GPU; không test nào bắt được.
- **Scratch static dùng chung là re-entrancy hazard:** `STATUS_PULSES`, `STATUS_DETONATIONS`, `DETONATE_RULE_SCRATCH`, `ORB_SHOCK_SCRATCH`, `VEC_SCRATCH` là static; `applySkillHitEffects` gọi `applyHitDamage` → `hurtServer` → NeoForge damage event → **re-enter** class này và clear/refill list giữa lúc đang iterate.
- **`HudSync` full-state, không dedup, không revision:** 16 field gửi lại mỗi lần `syncHud` (mỗi tick khi charge, mỗi 2 tick cho energy, mỗi lần từ chối). Không sequence number, không so sánh dirty.
- **Không bundle packet:** `recordControl` gửi 1 packet/lần; `signalAll` gửi cho mọi entry; zone pulse còn spawn `Start` mới. Có thể gộp thành `VfxBundle` mỗi tick.
- **`FRAME_GEOMETRIES` là list mutable static được nhét vào render state:** nếu một frame extract hai level state (chuyển dimension, portal preview, screenshot) thì `extract` thứ hai clear list mà state thứ nhất vẫn trỏ vào → level này render geometry của level kia.
- **Pipeline translucent có depth-write:** `MESH_SOLID` và `MESH_TEXTURED_SOLID` dùng `TRANSLUCENT` với `DepthStencilState(LESS_THAN_OR_EQUAL, true)` → che khuất popping giữa các effect chồng nhau; thứ tự phụ thuộc insertion order chứ không theo khoảng cách.
- **`launchSweep` vứt id VFX instance** → sweep không stop/extend/signal được, chỉ thu hồi bằng expiry.
- **`ObjMeshCache` I/O + parse trong `ConcurrentHashMap.computeIfAbsent`** → giữ bin lock suốt quá trình đọc/parse; và lỗi parse bị cache `ObjMesh.EMPTY` vĩnh viễn tới lần reload.
- **`/skill cast` và `/skill select` không gate quyền:** chỉ `energy refill` và `cooldown reset` có `LEVEL_GAMEMASTERS`. Bất kỳ ai cũng `/skill cast <id> 10` để full-charge tức thời.
- **`VfxPlayback` constructor ném `IllegalArgumentException` khi asset không có output**, được gọi từ network handler; đã catch nhưng message/log khác nhau ở 4 call site, không có negative cache nên parse+throw lặp lại mỗi `Start`.
- **`ServerSessionStore`/`VfxServerRuntime` có hai `ServerTickEvent.Post` độc lập** → thứ tự expiry so với gameplay read không tất định.

### 2.3 Bổ sung: `api/CastOriginResolver` và `api/EntityVfxFit` (212 dòng, thêm sau đợt rà chính)

Hai file này xuất hiện lúc 14:39–14:50, **sau khi các subagent đã đọc xong module**, nên được rà riêng ở đây.

**Điều làm đúng:** cả hai đều `static`/stateless, không giữ state; cả hai tách một overload "thuần toán" không phụ thuộc `Level`/`Entity` (`resolveOffsetPoint`, `frontSurfaceContact(Vec3, AABB)`) đúng để unit-test tất định. Và quan trọng nhất: chúng được dùng **chung cho cả telegraph phía client và cast phía server** (`EngineServerRuntime:824, 884, 1091, 1623, 1702` và `EngineTelegraphRenderer:111, 146, 195`), tức đã đóng được đúng khoảng lệch preview/cast mà mục R‑M nêu ở trên — ít nhất cho phần cast origin. Có test bao phủ (`NewArchetypesVdfTest:88-102, 164-167`), gồm cả phân biệt tay trái/phải và `BACK_RING` phẳng.

#### R‑M-new (MEDIUM) — Telegraph cast-origin chạy 3 raycast mỗi tick, không cache

`resolveSafeWorldOrigin` gọi `SkillAimQueries.clipBlocks` (1 raycast) rồi `resolveAimTargetPoint` gọi `SkillAimQueries.sweepProjectile` (raycast thứ 2), và cả hai được gọi **mỗi client tick** cho mỗi archetype có cast origin (`EngineTelegraphRenderer:111+112`, `146+147`). Thêm nữa `resolveAimTargetPoint` cấp phát `new ProjectileKinematics.ProbeHit()` mỗi lần gọi (dòng 131).

Đối chiếu nội bộ: nhánh `ELECTRIC_ORB` ngay dưới **đã có** cache theo `previous.spec` + throttle `(gameTime & 3) != 0` (dòng 128–134). Cùng file, cùng vấn đề, chỉ một nhánh được xử lý.

**Sửa:** áp cùng khuôn cache theo `(spec, casterPos, aim)` với throttle 4 tick cho cast-origin, và dùng lại một `ProbeHit` scratch thay vì cấp phát mới.

#### R‑L-new (LOW) — `EntityVfxFit` là cụm magic constant chưa suy ra được

`HALF_DIAGONAL`, `DEFAULT_RING_MARGIN = 0.22`, `MIN_CROWN_CLEARANCE = 0.34`, `MAX_CROWN_CLEARANCE = 0.56`, và trong `tetherCollarRadius` là `0.42 / 0.28 / 0.65`. Tất cả là giá trị tinh chỉnh bằng mắt, không có test nào khẳng định ý nghĩa hình học của chúng — cùng loại vấn đề với C‑M4 ở §4.2.

Thêm: `statusParams(target)` trả `Map.of(...)` cấp phát mới mỗi lần gọi, và được gọi cho từng status entry (`EngineServerRuntime:2192`) — tần suất thấp nên chỉ là LOW.

---

## 3. Module `:engine`

### 3.1 Tính năng

- **Energy** — `EnergyPool`: regen lazy theo tick qua `settle`; actor full-energy **không được lưu** (bị xoá), map chỉ giữ actor đang tụt. API `current/trySpend/refund/refill/freeze/unfreeze/tick/reconfigure/clear`. `trySpend` dung sai epsilon 1e-6.
- **Cooldown / charges** — `SkillChargeTracker`: ammo nhiều charge, một `nextRechargeAtTick`, catch-up nhiều charge. `ChargeSessionManager`: hold + correlation-ID fencing, `EARLY_TAP` dưới `minTicks`, ratio qua `ChargeSpec.ratioForHeldTicks`.
- **Damage immunity** — `DamageImmunityTracker`: window theo thời gian có hit-cap, theo tag hoặc global, merge khi overlap; passive shield ngưỡng máu thấp theo từng skill với cooldown riêng; block có thể nạp bằng energy (`energyCost + damage * energyPerDamage`); reaction mang knockback/heal/reflect/giảm CD.
- **Projectile & collision** — `ProjectileKinematics` (swept segment từng tick, bounce tiêu hết quãng trong tick, pierce + re-entry, terminal `UNLOADED`); `SweptSphere` (sphere–AABB chính xác bằng bisection); `NormalWallFrame` (wall định hướng: `containsPoint`, `intersectsSegment`).
- **Targeting** — `TargetFilter.allows(...)` 10 boolean, không kiểu platform; `TargetingRules` (cone scoring, clamp range `[16,40]`, keep-range ×1.25, LOS grace 15 tick).
- **Status** — `StatusTracker`: stacking (REFRESH/STACK_INTENSITY/EXTEND/HIGHEST), DoT có interval riêng, VFX renewal, detonation mark với chain radius/damage, query CC (`isStunned/isSilenced/isRooted`), `effectiveMoveMultiplier`, `shieldPotency`.
- **Zone / barrier / tether / telegraph** — `ThreeBeatEnvelope` (rise/hold/fall thuần), `TelegraphMath`, `SkillArchetypeMath` (`PulseCadence`, `sweepScoreSq`, `pullVelocity`, `mobilityImpulse`), `ElectricOrbPulse` (BFS chain lightning có tie-break id tất định).

### 3.2 Phát hiện

#### E‑C1 (CRITICAL) — Hai thẩm quyền cooldown song song; nhánh cooldown của `ChargeSessionManager` là dead code

`ChargeSessionManager` sở hữu `Map<CooldownKey, Long> readyAtTick` với `press`/`release` gate theo nó. Nhưng `commitCooldown` **chỉ được gọi từ unit test** (`SkillEngineRulesTest:307`). Production không bao giờ commit → `PressOutcome.COOLDOWN` và `ReleaseOutcome.COOLDOWN` không thể xảy ra, nhánh feedback `COOLDOWN` trong runtime cũng không thể chạy. Cưỡng chế cooldown thật nằm hoàn toàn ở `SkillChargeTracker` qua `preflightRejection`.

Nguy hiểm hơn: `release()` xoá hold **trước** khi trả `COOLDOWN`, nên nếu ai đó commit thật, một release bị từ chối vẫn tiêu mất charge.

**Sửa:** xoá `readyAtTick` + `commitCooldown`/`cooldownRemaining`/`pruneExpired`/`tickExpiredPlayers`/`resetCooldowns` khỏi `ChargeSessionManager` (chỉ giữ hold), hoặc biến nó thành thẩm quyền duy nhất và route `SkillChargeTracker` qua nó. Đồng thời đưa check `rem > 0` lên trước `activeHolds.remove(caster)`.

#### E‑C2 (CRITICAL) — Root skill JSON chấp nhận key lạ; một typo cấu hình lại skill trong im lặng

`onlyKeysIn` được áp cho 10 block con nhưng **không bao giờ áp cho object root**. `"cooldwon_ticks": 200` bị bỏ qua và `cooldown_ticks` rơi về default 20. Kết hợp với `optInt` fallback im lặng, lỗi cấu hình **vô hình lúc load**; `SkillCatalog` chỉ log rồi bỏ qua skill.

**Sửa:** `onlyKeysIn(root, Set.of(...29 key hợp lệ...), "skill")` ngay sau check schema.

#### E‑C3 (CRITICAL) — `:engine` không có boundary verification và không có lint gate

`:core` ép `-Xlint:all -Werror` và đăng ký `verifyCoreBoundary` + JaCoCo. `:engine` **không có gì**: không `-Xlint`, không task tương đương, không JaCoCo, `check` chỉ là `test`. Invariant "engine không phụ thuộc Minecraft/`:core`/`:runtime`" là comment, không phải kiểm tra.

**Sửa:** copy `VerifyCoreBoundaryTask` từ `core/build.gradle`, mở rộng `FORBIDDEN_CLASS_PREFIXES` thêm `dev/runrender/core`, wire vào `check`; thêm `-Xlint:all -Werror` và JaCoCo.

#### E‑H1 (HIGH) — Ba đường cong falloff bán kính khác nhau, không chia sẻ, không hằng số có tên

`aoeDamageAtDistance` dùng `1 - 0.75·d/r`; `knockbackVector` dùng `clamp(1 - 0.5·d/r, 0.25, 1)`; `pullVelocity` dùng `0.35 + 0.65·(1 - d/r)` với thêm `0.65` trên trục Y; runtime còn thêm damping `cur.x * 0.65`. Một vụ nổ trộn đường cong 1 cho damage và đường cong 2 cho knockback → không thể suy ra footprint từ JSON.

#### E‑H2 (HIGH) — `SkillJsonReader` ép kiểu sai thay vì báo lỗi

`optInt`/`optDouble`/`optBool`/`optStr` trả default khi giá trị **tồn tại nhưng sai kiểu** (hoặc int bị lẻ): `"cooldown_ticks": "30"` → 20; `"max_charges": 2.9` → 2; `"allow_lock_on": "false"` → true. Mâu thuẫn trực tiếp với hợp đồng "strict validation" của chính file và với các helper tick chính xác (`intValueExact`). `getAsJsonArray` còn được gọi không guard trên 4 block → ném `ClassCastException`/`IllegalStateException` thay vì `IllegalArgumentException`, và loader catch `Exception` rồi **bỏ cả skill**.

#### E‑H3 (HIGH) — `summaryDamageMax` của beam đếm thiếu một pulse

`damagePerPulse * Math.max(1, durationTicks / pulseIntervalTicks)` dùng **chia nguyên** (floor), trong khi `PulseCadence` bắn tại `start, start+i, … < start+duration`, tức `ceil(duration/interval)`. Với `duration=10, interval=4`: báo 2 trong khi thực tế 3 pulse (0, 4, 8). Fixture test dùng `24/4` — chia hết — nên không phát hiện được.

#### E‑H4 (HIGH) — `NormalWallFrame.intersectsSegment` cấp phát 4 mảng mỗi lần gọi và chứa biến chết

Dòng ~146–152 tạo `boundsMin`, `boundsMax`, `p0`, `p1` bằng `new double[]{...}` ×4, và **không cái nào được dùng** bởi code slab inline ngay sau; file tự thú nhận bằng comment `// Wait — avoid heap array allocations!`. Đây là hot path (mỗi projectile × mỗi barrier địch × mỗi tick; mỗi entity × mỗi tick cho barrier contact), mâu thuẫn với chính claim "Pure allocation-free math" ở đầu class. Comment debug-thành-tiếng lọt vào production là dấu hiệu thiếu review gate.

**Sửa:** xoá `tMin`, `tMax`, 4 mảng và 2 biến `p0/p1`; khởi tạo `tnMin = 0.0`, `tnMax = 1.0`.

#### E‑H5 (HIGH) — Rò rỉ đơn vị tick/giây; `TICKS_PER_SECOND` khai báo nhưng không dùng

Engine tham số hoá theo tick, nhưng thời gian vượt biên đơn vị ở 4 dạng: `VfxBinding.tailSeconds` (giây), `maxFlightSeconds()` chia literal `20.0` bốn lần, `ThreeBeatEnvelope.TICKS_PER_SECOND = 20.0` **không được tham chiếu ở đâu** (grep 0 hit — runtime giữ bản copy riêng), và runtime lại hard-code `/ 20.0` ở 4 chỗ. Magic `20` còn xuất hiện dưới dạng `20 * 30`, `20 * 60`, `20 * 300` ở 9 nơi.

#### E‑H6 (HIGH) — Method "query" lại mutate state

`availableCharges`, `rechargeRemainingTicks`, `castCooldownRemainingTicks` đều gọi `syncState`, hàm này hồi charge, ghi lại `nextRechargeAtTick` và **xoá entry**. HUD gọi cả ba liên tiếp với cùng `now` nên idempotent — nhưng bất kỳ caller nào truyền `now` khác (tick dự đoán phía client, tick replay, command debug) sẽ **đẩy nhanh đồng hồ hồi**. Cùng hình dạng ở `EnergyPool.current` (settle lazy + xoá entry khi đầy).

#### E‑H7 (HIGH) — `TargetFilter.allows` là chữ ký 10 boolean

Mỗi call site phải truyền `isSelf, isAliveAttackable, isArmorStand, isTamed, ownedByCasterOrAlly, isAllied, isVillagerOrPlayerGolem, isHostile, isPlayer, canHarmPlayer` theo vị trí; test truyền 10 literal nên không đọc được. Đổi thứ tự là thay đổi hành vi im lặng.

#### E‑M (MEDIUM)

- `EnergyPool.freeze` có thể bị drop im lặng qua `pruneFrozenOverflow` (trần `MAX_FROZEN = 4096`) → pool của người chơi disconnect âm thầm thành đầy. `reconfigure` còn clamp `current` xuống không thông báo.
- `EnergyPool.current(null)` trả `maxEnergy` → bất kỳ UUID thiếu đọc ra "có đầy energy"; `trySpend`/`refund` lại guard null. Chính sách không nhất quán.
- `StatusTracker` bắn cả PULSE và EXPIRED cho cùng status trong cùng `stepTick` (pulse khi `now <= expires`, expire khi `now >= expires`). Test khẳng định điều này là cố ý, nhưng caller coi hai event là rời nhau sẽ ăn thêm một tick damage. Thêm nữa: `DOT` nhân potency theo stack còn `shieldPotency` cộng raw potency bỏ qua stack.
- `model` import `rules` (đảo tầng): `ZoneSpec`/`BarrierSpec` import `ThreeBeatEnvelope`, rồi hard-code tham số envelope thay vì dùng `DEFAULT_ZONE`/`DEFAULT_WALL` — hai hằng số đó thành dead code, cặp magic `(0.25, 0.2)` và `(0.5, 0.55)` bị nhân đôi.
- Cấp phát record `Key` mỗi lần tra cứu ở `ChargeSessionManager`, `SkillChargeTracker`, `RecastTracker`, `CombatTriggerGate` — trong khi module anh em `:core` cưỡng chế zero-alloc.
- `CombatTriggerGate.tryBegin` commit ICD trước khi reaction chạy; reaction ném lỗi thì ICD đã tiêu, không có API rollback.
- `SkillCatalog` gộp id trùng im lặng: `skills.put(spec.id(), spec)` key theo `id` trong JSON chứ không theo path, nên hai file cùng `id` ghi đè nhau không cảnh báo.
- Hai hook immunity dùng basis damage khác nhau: window dùng `getAmount()`, passive dùng `getNewDamage()` → `energy_per_damage` tính tiền khác nhau cho cùng một đòn.

---

## 4. Module `:core`

### 4.1 Tính năng

- **`model`** (13 file, 1.219 dòng) — bất biến, eval không cấp phát: `Vec3` (finite-checked), `Orientation` (basis `double[9]`), `ScalarExpr` sealed (`Const/Time/Param/Unary/Binary/Clamp/CurveSample`), `VectorExpr`, `Curve`/`ColorCurve`, `PathSpec` sealed (`Point/Linear/Bezier/Helix`), `VisualSpec` sealed (`Billboard/Plane/Radial/Ribbon/VolumeSmoke/Arc/Distortion/Mesh`), `EmitterSpec`, `SkillDefinition`.
- **`definition`** (3 file, 935 dòng) — `VdfJsonReader` (schema nghiêm, thông điệp lỗi theo path như `phases.foo.elements[2].material.color[1]`), `VdfExprParser`, `VdfValidator`. ID mesh procedural được **sinh** thành chuỗi ổn định từ tham số (`runrender:procedural/torus/r750_t220_s24_p12`) nên cache GPU theo resource id không cần key hash riêng — chi tiết tốt.
- **`playback`** (3 file, 577 dòng) — `SkillSession` (orchestrator: `tick`, `seekTo` tất định có replay input, `sample`/`sampleBetween`, `signal`, `schedule*`, `holdIsolatedEnd`, `restorePreviewFrom`), `PhaseClock`, `SignalPayload`.
- **`simulation`** (7 file, 2.122 dòng) — `ParticleSimulator` (pool SoA: accel, turbulence, drag, vortex confinement, bounce theo block, mesh basis, trail ring, RNG có seed), `RibbonSimulator`, `ArcGenerator` (arc fractal + forking + pulse gating), `SkillSimulator`, `SpaceTransform`, `TerrainSample`, `SurfaceContact`.
- **`presentation`** (9 file, 2.205 dòng) — 6 buffer SoA, `RenderSnapshot`, `FrameInterpolator` (lerp + `slerpBasis`), `VolumeSlicer` (FBM 3D → quad).

### 4.2 Phát hiện

#### C‑H1 (HIGH) — Mất lịch sử ribbon ở nhánh trailing drain

Sau khi phase kết thúc, state là `trailingDrainOnly` và dùng `stepTrailingOnly`, đường này chỉ *già hoá* mẫu chứ không đẩy mẫu mới. `FrameInterpolator.interpolateRibbons` khớp strip theo `(slot, visit, seq)` và **chỉ lerp đầu** strip, copy phần còn lại nguyên từ `curr`. Vì đầu strip tĩnh, lerp thành no-op, và khi `advanceAges` evict từ đầu ring buffer thì `prev.stripStart()` trỏ sang điểm vật lý **khác** với frame trước → pop vị trí đúng ở ranh giới drain.

Đây chính là nơi tuyên bố "nội suy liên tục ≥120 Hz" yếu nhất, và cũng là đường duy nhất bị loại khỏi phép đo zero-alloc.

**Sửa:** đánh index theo *định danh điểm* thay vì offset từ `stripStart`: thêm `sampleSeq` tăng đơn điệu cho mỗi điểm trong `RibbonSlot`, export ra, rồi match `(runSeq, sampleSeq)`.

#### C‑H2 (HIGH) — Khớp strip O(n²) ở mọi lần nội suy trail/ribbon/arc/volume

`TrailBuffer.findMatchingStrip`, `RibbonBuffer.findMatchingStrip`, `ArcBuffer.findMatchingStrip`, `VolumeBuffer.findMatching` đều là **linear scan**, và `FrameInterpolator` gọi chúng **bên trong** vòng lặp per-strip → `O(strips² × points)` mỗi frame. Với 64 trail: tối thiểu 4.096 so sánh/frame; arc `arcCount=14, segments=8` có fork có thể vượt 96 strip → ~9.000 scan/frame.

Đối chiếu: `ParticleBuffer.findMatching` đã **O(1)** qua `lookupByPoolIndex`. Đây là refactor ~40 dòng đã có sẵn khuôn mẫu ngay trong cùng package.

#### C‑H3 (HIGH) — `VolumeSlicer.sliceSingle` tính lại frame trực giao và đọc spec cho từng volume, từng frame

Chuỗi `Math.hypot` + cross product + 3 dot basis được tính **lại cho mỗi volume mỗi lần slice**, cộng `densityOverLife().sample()` / `scaleOverLife().sample()` vốn là **linear scan** trên curve. Với `slices=10, grid=8`: 640 mẫu × 2 lần gọi `evaluateDensity` (một cho alpha, một cho self-shadow) = **1.280 lần FBM 3 octave mỗi volume mỗi frame**; mỗi `fbm3` = 3 × `valueNoise3` × 8 `hash01` = 24 hash → ~30.000 hash/volume/frame. Đây là chi phí CPU chi phối toàn engine, và pass self-shadow nhân đôi vô điều kiện khi `absorption > 0` (default 0.45).

**Sửa:** (a) hoist frame + basis nghịch đảo ra ngoài vòng slice (~15 %); (b) gate lần `evaluateDensity` thứ hai sau `alpha > 0.01f` thay vì `> 1e-3f`; (c) cache `lifeDensity`/`lifeScale` theo bucket progress; (d) 2 octave khi `turbulence < 0.5`.

#### C‑M1 (MEDIUM) — `SkillSession.setParam` sửa timeline mỗi lần gọi, có thể tăng vô hạn

`setParam` gọi `recordImmediate` → `inputs.subList(nextInput, size).clear()` rồi `add` — **phá mọi input đã lên lịch phía sau** và, khi gọi lặp ở cùng effect time, làm `inputs` phình không trần. Đây là list unbounded duy nhất của module, và `VfxPlayback` gọi `setParam` từ UI slider. `setSyncedParam` (biến thể an toàn) tồn tại song song nhưng tên không gợi ý khác biệt.

**Sửa:** coalesce nếu input cuối cùng cùng `(time, param)`; đổi tên thành `setParamAndTruncateFuture`, giữ `setParam` là live-set thuần; thêm test khẳng định `inputs.size()` ổn định sau 1.000 lần gọi.

#### C‑M2 (MEDIUM) — Lỗ hổng validation: tên `Param` không bao giờ được đối chiếu

`parseParams` dựng `ParamSpec`; `VdfExprParser` tạo `Param` từ **bất kỳ** chuỗi nào. Không chỗ nào kiểm mọi tên `Param` có tồn tại trong `def.params()`. `ScalarExpr.Param.eval` gọi `ctx.param(name)` và `ReusableEvalContext.param` **trả `0.0` khi miss**.

Nghĩa là `{"param": "powr"}` (typo) validate sạch và **âm thầm eval ra 0.0 suốt đời effect** — lỗi kiểu "nuốt lặng lẽ" duy nhất trong một validator vốn rất nghiêm.

**Sửa:** visitor ~25 dòng duyệt mọi `ScalarExpr`, thu tên `Param`, `require(params.containsKey(name), path, ...)`.

#### C‑M3 (MEDIUM) — `Curve.ONE` là default sai ngữ nghĩa cho `alphaOverLife`

`parseCurve(null)` trả `Curve.ONE`. Đúng cho `widthOverLife`/`sizeOverLife`, **sai cho `alphaOverLife`**: particle mặc định là sprite kích thước và alpha không đổi rồi **biến mất đột ngột** ở `nextAge >= lifetime`. Mọi engine khác mặc định fade-out. Tương tự `densityOverLife` default `ONE` khiến volume không bao giờ tan dần.

**Sửa:** thêm `Curve.alphaRamp()` / `linearFalloff()` và dùng default theo ngữ cảnh ở 4 call site.

#### C‑M4 (MEDIUM) — Hằng số magic và trần cứng không suy ra được

- `MAX_EMITTERS = 64`: `emitForElement` **trả về im lặng** khi `emitterSlot >= 64`; phase có 65 emitter mất toàn bộ phát xạ từ cái 65 trở đi, không exception, không log.
- `Math.min(toSpawn, spec.capacity())`: `rate` bị chặn ngầm theo `capacity` **mỗi tick** → `rate: 400, capacity: 64` phát 64/tick (1.280/s) trong khi tác giả tin là 400/s; ở 120 Hz substep cùng tác giả nhận 7.680/s. Rate trở thành phụ thuộc frame-rate.
- `substeps = max(2, round(dt * 120.0))`: số `120` nhân đôi `VfxPlayback.MIN_VFX_FPS` qua biên module (mà `:core` không được tham chiếu — đúng), nên đổi một bên thì sampling ribbon lệch grid substep. Một tick catch-up 1 giây sinh **120 mẫu ribbon mỗi element**.
- Năm dải epsilon khác nhau cho cùng khái niệm "vector độ dài 0" (`1e-12`, `1e-10`, `1e-9`, `1e-6`, `1e-5`).

**Sửa:** gom về `Epsilons` + `VdfLimits` trong `model`; đưa `MAX_EMITTERS` và trần spawn ra validation lúc parse để tác giả nhận lỗi thay vì bị cắt im lặng.

#### C‑M5 (MEDIUM) — `advanceAlive` quét toàn pool mỗi substep

Vòng `for (i = 0; i < poolCapacity; i++)` với `poolCapacity = max(32, tổng capacity mọi emitter)`. Định nghĩa 40 emitter × capacity 64 → pool **2.560 slot quét 6 lần/tick 20 Hz = 15.360 vòng/tick** dù chỉ 10 hạt sống. Pool được cấp theo *tổng mọi phase* trong khi chỉ một phase sống tại một thời điểm.

**Sửa:** duy trì `activeList` int[] compact với swap-remove; cấp pool theo `max over phases`.

#### C‑M6 (MEDIUM) — `Curve.sample` / `ColorCurve.sample` là linear scan gọi per-particle per-frame

Với `colorOverLife` 10 keyframe và 256 hạt: 2.560 so sánh/frame ở 60 FPS = 153.600/s cho mỗi emitter.

**Sửa:** bake thành LUT 64 entry lúc construction (miền `[0,1]`), `sample` thành `lut[(int)(t*63)]`.

#### C‑L (LOW)

Dead code đã xác minh (0 usage ngoài khai báo): `Curve.isConstant()`, `Vec3.UP`, `Vec3.FORWARD`, `ParticleBuffer.hasVelocityOrientation` (ghi nhưng không đọc), `SkillDefinition.ElementSpec` hai constructor phụ (kèm adaptor `Vec3 → VectorExpr` cấp phát 4 object và **làm mất** khả năng biểu thức của offset), `RunRenderEngine` (class marker 11 dòng), `ChargeSessionManager.sheetLateralOffset`… `StatusTracker.isRooted`.

Thêm: `SurfaceContact.plane` và `TerrainSample.found` là field public ghi/đọc không nhất quán; `VdfJsonReader.parseVisual` suy luận `kind` bằng ladder `o.has(...)` 14 nhánh nên element có cả `"ribbon"` và `"plane"` thành ribbon và **bỏ qua plane** không cảnh báo.

#### C‑Coverage

- LINE 88.4 % nhưng **BRANCH 69.3 %** và branch **không được gate**.
- Thấp nhất: `VolumeBuffer` 68.0 % · `ArcGenerator` 73.2 % (branch 54.7 %) · `VolumeSlicer.QuadOutput` 74.4 % · `RibbonBuffer` 75.0 % · `FrameBuffer` 75.3 % · `ParticleBuffer` 78.0 %.
- Các dòng chưa phủ **đúng là** đường growth và delta: `FrameBuffer.ensureCapacity`, `VolumeBuffer.ensureCapacity`, `FrameBuffer.applyAnchorDelta`, `VolumeBuffer.applyAnchorDelta` — tức **toàn bộ đường hiệu chỉnh anchor drift đang sống** có 0 coverage, và đây chính là path chỉ chạy khi scene vượt sizing ban đầu (fail ở production @260 FPS nhưng không bao giờ fail với fixture 8 phần tử).
- Không có test class riêng: `VdfExprParser`, `VdfValidator`, `PhaseClock`, `ArcBuffer`, `TrailBuffer`, `ArcGenerator`, `ParticleSimulator`, `RibbonSimulator`, `SkillSimulator`.

---

## 5. Tổng hợp ưu tiên

| # | Mức | Vấn đề | Module | Chi phí sửa | Tác động |
|---|---|---|---|---|---|
| 1 | CRITICAL | `Identifier.parse` không validate, gọi trong tick → crash server từ datapack | engine + runtime | Trung bình (đổi 15+ field sang `Identifier`, parse lúc load) | Chặn crash do nội dung |
| 2 | CRITICAL | `onServerTick` không có try/catch → 1 effect lỗi giết tick toàn server | runtime | Thấp (~8 khối try/catch) | Cô lập lỗi |
| 3 | CRITICAL | Hai thẩm quyền cooldown; nhánh `ChargeSessionManager` dead code + `release()` tiêu hold trước khi từ chối | engine | Thấp | Loại bỏ double-spend tiềm ẩn |
| 4 | CRITICAL | `:engine` không có lint/boundary/coverage gate | engine | Thấp (copy từ `:core`) | Bảo vệ invariant kiến trúc |
| 5 | HIGH | `WeakHashMap` value giữ strong key → không tự evict; `detachedFallback` không bao giờ xoá | runtime | Thấp | Chặn leak world/session |
| 6 | HIGH | `history` append vô hạn, serialize toàn bộ vào mỗi `Start` | runtime | Trung bình | Chặn leak heap + packet phình |
| 7 | HIGH | Catch-up loop không cap → death spiral | runtime | Thấp (<10 dòng) | Chống sập FPS khi lag |
| 8 | HIGH | Khớp strip O(n²) ở trail/ribbon/arc/volume | core | Thấp (~40 dòng, có khuôn mẫu `ParticleBuffer`) | Bỏ tường scaling |
| 9 | HIGH | Workbench filter+sort+alloc mỗi frame; catalog copy mỗi frame | runtime | Trung bình | Bỏ GC pressure đúng lúc profile |
| 10 | HIGH | Không có vertex/quad budget mỗi effect | runtime | Trung bình | Chặn blow-up VRAM/heap |
| 11 | HIGH | `selectedSkills` không dọn khi logout | runtime | Rất thấp (1 dòng) | Chặn tăng vô hạn |
| 12 | HIGH | Root skill JSON không `onlyKeysIn`; `opt*` ép kiểu im lặng | engine | Thấp | Biến lỗi cấu hình thành parse error |
| 13 | HIGH | Beam `summaryDamageMax` chia nguyên → thiếu 1 pulse | engine | Rất thấp | Đúng số liệu HUD |
| 14 | HIGH | `NormalWallFrame` 4 mảng chết + comment debug trong production | engine | Rất thấp | Zero-alloc đúng như claim |
| 15 | HIGH | Mất lịch sử ribbon ở trailing drain | core | Trung bình | Giữ claim ≥120 Hz |
| 16 | HIGH | Tên `Param` không validate → typo eval ra 0.0 | core | Thấp (~25 dòng) | Bắt lỗi tác giả |
| 17 | MEDIUM | God class `EngineServerRuntime` (2.581 dòng, 13 trách nhiệm) | runtime | Cao (refactor lớn) | Test được, giảm merge conflict |
| 18 | MEDIUM | `VolumeSlicer` tính lại frame + double density eval | core | Thấp | ~15–30 % CPU volume |
| 19 | MEDIUM | `setParam` phá input tương lai + list unbounded | core | Thấp | Chặn leak + mất signal |
| 20 | MEDIUM | Ba falloff curve không chia sẻ; tick/giây rò rỉ; ba quy ước expiry | engine | Trung bình | Bỏ lớp bug cân bằng |
| 21 | MEDIUM | Trùng lặp terrain column (client/server) và mesh lighting (CPU/GLSL) | runtime | Trung bình | Chặn lệch preview/cast |
| 22 | MEDIUM | Scratch static re-entrancy; `HudSync` full-state; không bundle packet | runtime | Trung bình | Chống bug khó tái hiện |
| 23 | MEDIUM | Mặc định `Curve.ONE` cho alpha/density; `MAX_EMITTERS` cắt im lặng | core | Thấp | Chất lượng mặc định |
| 24 | MEDIUM | Branch coverage 69.3 % không gate; growth/anchor-delta path 0 coverage | core | Thấp | Bắt lỗi ở 260 FPS |

Ghi chú: `api/CastOriginResolver` + `api/EntityVfxFit` (212 dòng, thêm lúc 14:39–14:50, sau đợt rà chính) được rà riêng ở **§2.3**, sinh thêm 2 mục R‑M-new và R‑L-new.

---

## 6. Lộ trình đề nghị

**Đợt 1 — ổn định (rủi ro cao, chi phí thấp):** #1, #2, #3, #5, #7, #11, #13, #14. Toàn bộ là sửa cục bộ và loại bỏ crash/leak/death-spiral.

**Đợt 2 — bảo vệ kiến trúc:** #4 (gate `:engine`), #24 (gate branch coverage), #12 (validation root + ép kiểu), #16 (validate `Param`). Sau đợt này, các invariant đang chỉ là comment sẽ được máy kiểm.

**Đợt 3 — hiệu năng có bằng chứng:** #8, #18, #9, #10, #6. Đo lại bằng `:runClient` thật @1920×1080 trên RTX 3050 Ti, ghi rõ GPU + trạng thái shader pack theo AGENTS.md §7 — hiện **chưa có số đo nào** cho các thay đổi này.

**Đợt 4 — tái cấu trúc:** #17 (tách `EngineServerRuntime`), #20 (thống nhất falloff/đơn vị/expiry), #21 (khử trùng lặp client/server). Đợt này nên làm sau khi đã có test bao phủ hành vi hiện tại, vì hiện `EngineServerRuntime` không unit-test được.

---

## 7. Kết luận

Kiến trúc **đúng hướng và kỷ luật hơn mức thường thấy**: tách 3 module với ranh giới rõ, `:core` thực sự platform-free và được kiểm bằng bytecode, zero-allocation được assert tới từng byte, determinism (seek, seed, substep) được coi là yêu cầu hạng nhất và có test chứng minh. Đây là nền tốt.

Điểm yếu **không nằm ở vòng lặp nóng hiển nhiên** mà ở bốn chỗ:

1. **Biên giới tin cậy** — `:engine` nhận asset ID dạng `String` từ datapack, `:runtime` parse chúng bằng `Identifier.parse` ngay trong tick, và tick không có fault isolation. Một datapack sai tạo crash server thay vì một log.
2. **Vòng đời** — `WeakHashMap` không self-evict, `detachedFallback` và `selectedSkills` không bao giờ được dọn, `history` không cap. Tất cả đều tăng đơn điệu theo thời gian chạy.
3. **Bất đối xứng cưỡng chế** — `:core` có lint + boundary + coverage, `:engine` không có gì, `:runtime` không có test nào chạm `EngineServerRuntime`/`VfxServerRuntime`. Những invariant quan trọng nhất đang được giữ bằng kỷ luật con người, không bằng máy.
4. **Chi phí scaling theo nội dung, không theo pixel** — khớp strip O(n²), `VolumeSlicer` tính lại mỗi volume, `advanceAlive` quét toàn pool, Workbench sort mỗi frame. Module vốn ám ảnh về allocation lại để chi phí tăng theo *số thứ tác giả thêm vào*, đúng thứ sẽ chạm trần đầu tiên khi có content pack thật.

Hai việc có đòn bẩy lớn nhất là **#1 + #2** (khoảng 60 dòng, biến bốn lớp bug vô hình thành thông điệp lúc parse và cô lập lỗi runtime) và **#4** (biến các invariant kiến trúc từ comment thành build gate).
