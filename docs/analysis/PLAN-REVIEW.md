# Đánh giá Kế hoạch khắc phục — đối chiếu với mã hiện tại

**Đối tượng:** Kế hoạch 4 đợt (Đợt 1–4) · **Mã đối chiếu:** snapshot 2026-12-06 17:17 · 143 file Java, không file nào đổi từ 15:52.
**Phương pháp:** mỗi mục trong kế hoạch được kiểm trực tiếp bằng grep/đọc file, không dựa vào review trước.

---

## Kết luận tổng

Kế hoạch **đúng hướng và đúng thứ tự ưu tiên**. Nguyên tắc phân đợt (vá cục bộ → khóa gate → tối ưu có đo → tái cấu trúc) là chuẩn và phù hợp với thực trạng: phần lớn rủi ro của dự án nằm ở biên giới tin cậy (`:engine` nhận dữ liệu chưa validate, `:runtime` parse giữa tick) và ở vòng đời state, không nằm ở thuật toán.

**Độ phủ: 20/24 mục ưu tiên của review có trong kế hoạch** (tốt). 4 mục bị bỏ sót, trong đó 1 mục HIGH.

**Ba điểm cần sửa trước khi thực thi:**

| # | Mức | Vấn đề |
|---|---|---|
| 1 | **Chặn build** | E‑C1 liệt kê method cần xoá nhưng thiếu 3 call site — làm đúng nguyên văn sẽ không compile |
| 2 | **Rủi ro hồi quy** | E‑H2 (strict validation) có blast radius lớn nhất kế hoạch, nhưng chưa có bước chuyển tiếp |
| 3 | **Bỏ sót** | R‑H7 (reparse catalog đồng bộ trên main thread) là HIGH nhưng không có trong kế hoạch |

---

## 1. Xác nhận bug `offsetSpace` / `orientationSpace`

**Bug có thật, đã xác minh, và đang ảnh hưởng asset ship sẵn.**

**Vị trí:** `SkillSimulator.java:185` trong nhánh `else` (khi `path.space() != orientationSpace`):

```java
space.resolveVector(el.orientationSpace(), tmpOffset, 0);   // ← phải là el.path().space()
```

Và `SkillSimulator.java:369` (overload ground-follow) — **cùng lỗi**:

```java
space.resolveVector(el.orientationSpace(), offScratch, 0);  // ← phải là el.path().space()
```

**Element bị ảnh hưởng thật:** `assets/runrender/vdf/aegis_parry.vdf.json` → `parry_shock_torus`:
- `offset: [0.0, 0.45, 0.0]`
- `orientationSpace: "WORLD"`
- `path.space`: mặc định `LOCAL`

Tại `yaw = 0` hai cách resolve cho cùng kết quả (vector +Y bất biến với phép quay yaw). Tại `yaw = 90°`, cách đúng nghiêng vòng shockwave 0.45 block về phía mặt nhìn; cách lỗi giữ nguyên trục Y thế giới → lệch khỏi tâm nhân vật khi nhân vật quay.

**Vì sao test hiện tại không bắt:** cả 5 fixture có `orientationSpace` đều hoặc không đặt `offset` cùng lúc, hoặc chỉ dùng `orientationSpace: LOCAL` (no-op vì `path.space` cũng LOCAL). Không fixture nào luyện tổ hợp `path.space=LOCAL` + `orientationSpace=WORLD` + `offset≠0`.

→ Đề xuất test quét toàn bộ VDF built-in ở `yaw=90°` trong kế hoạch là **đúng và cần thiết**.

---

## 2. Đối chiếu từng mục

### Đợt 1

| Mục | Kế hoạch | Đối chiếu | Kết luận |
|---|---|---|---|
| **R‑C1** | Validate regex ở `:engine`, cache `Identifier` ở `:runtime` | `Identifier.parse(` xuất hiện **23 lần** trong `EngineServerRuntime`; `onServerTick` có **0** `try/catch` trong ~230 dòng. Toàn bộ asset trong `data/runrender/skills/*.json` (19 giá trị) và `integrationTest` (10 giá trị, gồm `aimcheck:`) đều khớp regex đề xuất — không giá trị nào bị từ chối oan. | ✅ **Đúng.** Quyết định giữ `String` ở `:engine` là chính xác: dùng `Identifier` sẽ tự vi phạm E‑C3. |
| **R‑C2** | Tách 11 pha, mỗi pha `try/catch` + drop-and-log | Đã xác nhận `onServerTick` không có guard nào. Mẫu `tickMap` ở `ClientVfxManager` là hình mẫu đúng để bám theo. | ✅ **Đúng.** |
| **R‑H1** | `WeakHashMap` → `IdentityHashMap` | Xác nhận `byServer` là `WeakHashMap`, `synchronized` ở 6 method. **Lưu ý:** `peek(null)`/`remove(null)` đang được test ở `CameraShakeAndTelegraphTest:98-103` — đổi map phải giữ nguyên nhánh `detachedFallback`, chỉ đổi `byServer`. | ✅ Đúng, kèm lưu ý |
| **R‑H2** | `SESSIONS.remove(null)` trong `onServerStopping` | Xác nhận: `onServerStopping` chỉ gọi `remove(server)`, không bao giờ `remove(null)`. | ✅ **Đúng.** |
| **R‑H4** | `selectedSkills.remove(...)` khi logout | Xác nhận `selectedSkills` chỉ bị xoá trong `onCatalogReloaded` (dòng 392-393) khi skill không còn tồn tại, **không** trong `onPlayerLogout`. | ✅ **Đúng.** |
| **R‑H8** | `MAX_CATCHUP_TICKS = 4` + seek | Xác nhận **không tồn tại** bất kỳ hằng số catch-up nào trong `VfxPlayback`; vòng `for (tick = simulatedServerTick; tick < targetTick; ...)` không cap. | ✅ **Đúng.** |
| **E‑C1** | Xoá `readyAtTick` + 5 method cooldown khỏi `ChargeSessionManager` | Xác nhận `commitCooldown` chỉ được gọi từ `SkillEngineRulesTest:307`. **NHƯNG danh sách sửa thiếu 3 chỗ** — xem §3.1. | ⚠️ **Đúng chẩn đoán, thiếu edit list** |
| **E‑H3** | `Math.ceil` cho `summaryDamageMax` của beam | Xác nhận `SkillSpec.java:583-584` dùng chia nguyên `durationTicks / pulseIntervalTicks`; `PulseCadence` bắn `ceil(duration/interval)` lần. Công thức thay thế `(d + i - 1) / i` là integer-ceil đúng. | ✅ **Đúng.** |
| **E‑H4** | Xoá 4 mảng chết + comment debug | Xác nhận `NormalWallFrame` ~dòng 146-152 có `new double[]{...}` ×4 không dùng, kèm comment `// Wait — avoid heap array allocations!` | ✅ **Đúng.** |

### Đợt 2

| Mục | Kế hoạch | Đối chiếu | Kết luận |
|---|---|---|---|
| **E‑C3** | `-Xlint -Werror` + `verifyEngineBoundary` + JaCoCo cho `:engine` | Đã grep `engine/build.gradle`: `-Xlint`=0, `-Werror`=0, `verifyEngineBoundary`=0, `jacoco`=0. Xác nhận trống hoàn toàn. | ✅ **Đúng.** |
| **E‑C2** | `onlyKeysIn` cho root skill JSON | Xác nhận `onlyKeysIn` có mặt ở 10 block con nhưng **không** ở object root. | ✅ **Đúng.** |
| **E‑H2** | `opt*` throw thay vì fallback im lặng | Xác nhận 4 helper ở `SkillJsonReader:583-600`, fallback im lặng; `getAsJsonArray` không guard ở 4 block. **Blast radius:** 5 skill JSON ship sẵn + 6 file integrationTest đều đi qua 4 helper này. `SkillCatalog` catch `Exception` rồi **bỏ cả skill trong im lặng**. | ⚠️ **Đúng nhưng cần 2 bước** — xem §3.2 |
| **C‑M2** | Duyệt cây expr, validate `Param(name)` tồn tại | Xác nhận `ReusableEvalContext.param` trả `0.0` khi miss (`SkillSimulator:40`). Typo thành 0.0 lặng im. | ✅ **Đúng.** |
| **C‑Coverage** | Test `FrameBuffer`/`VolumeBuffer` growth + `applyAnchorDelta`, nâng gate BRANCH | Xác nhận coverage hiện tại LINE 88.4 % / BRANCH 69.3 %, gate chỉ chặn LINE. Các dòng `ensureCapacity` và `applyAnchorDelta` chưa phủ. | ✅ **Đúng.** |

### Đợt 3

| Mục | Kế hoạch | Đối chiếu | Kết luận |
|---|---|---|---|
| **C‑H2** | O(n²) → O(1) cho 4 buffer | Xác nhận linear scan trong `TrailBuffer`, `RibbonBuffer`, `ArcBuffer`, `VolumeBuffer`. `ParticleBuffer` đã O(1) — khuôn mẫu có sẵn. | ✅ **Đúng.** Thêm cảnh báo khoá định danh — xem §3.3 |
| **C‑H1** | `sampleSeq` cho ribbon chống giật ở trailing drain | Nhất quán với review. Kèm điều kiện: phải cùng lúc với C‑H2 vì cả hai đụng `FrameInterpolator`. | ✅ Đúng |
| **C‑M5** | `activeIndices` compact + swap-remove cho `advanceAlive` | Nhất quán. `MAX_EMITTERS = 64` xác nhận tại `ParticleSimulator:14`, pool cấp theo tổng mọi phase. | ✅ Đúng |
| **C‑H3** | Hoist frame + cache curve trong `VolumeSlicer` | Nhất quán với review. | ✅ Đúng |
| **C‑M6** | LUT 64 mẫu cho `Curve`/`ColorCurve` | Nhất quán. | ✅ Đúng |
| **R‑H6** | Cache filtered/sort cho Workbench + `entry()` O(1) | Xác nhận `filteredEntries()` được gọi **6 lần** (dòng 167, 432, 603, 665, 719 + trong chính nó), và `out.sort` ở dòng 203 — sort lại mỗi khung. | ✅ **Đúng.** |
| **R‑M-new** | Cache + throttle cast-origin ở telegraph | Xác nhận `EngineTelegraphRenderer:111+112` và `146+147` gọi 2 raycast mỗi client tick; nhánh `ELECTRIC_ORB` ngay dưới (dòng 128-134) **đã có** cache + throttle `(gameTime & 3)`. | ✅ Đúng (mục bổ sung) |
| **R‑H9** | Budget vertex + `droppedQuads` | Xác nhận `MAX_VERTICES`=0, `droppedQuads`=0, `budget`=0 trong `VfxGeometry`. | ✅ **Đúng.** |
| **R‑H3** | Coalesce `SET_PARAM` + cap history | Xác nhận `entry.history.add(control)` không có cap, không coalesce. | ✅ **Đúng.** |

### Đợt 4

| Mục | Kế hoạch | Đối chiếu | Kết luận |
|---|---|---|---|
| **R‑H5** | Tách god class 2.581 dòng | Nhất quán. Đây là mục chi phí cao nhất; nên làm sau khi R‑C1/R‑C2 đã ổn định vì chúng đụng cùng file. | ✅ Đúng thứ tự |
| **E‑H5** | Hợp nhất tick↔giây | Xác nhận `ThreeBeatEnvelope.TICKS_PER_SECOND` **khai báo nhưng không dùng** (grep 4 hit: 1 khai báo ở engine, 3 dùng bản copy riêng ở `VfxServerRuntime:35,165,247`). | ✅ **Đúng.** |
| **E‑H1/E‑H6/E‑H7/R‑M** | Falloff, query-thuần, `TargetFacts`, khử trùng lặp terrain/lighting | Nhất quán với review. | ✅ Đúng |

---

## 3. Ba điểm phải sửa trong kế hoạch

### 3.1 E‑C1 — edit list thiếu 3 chỗ, làm đúng nguyên văn sẽ không compile

Kế hoạch ghi: "xoá dead cooldown tracking (`readyAtTick`, `commitCooldown`, `cooldownRemaining`, `pruneExpired`, `resetCooldowns`)". Nhưng còn 3 nơi tham chiếu:

| File | Dòng | Nội dung | Hành động |
|---|---|---|---|
| `ChargeSessionManager.java` | 134 | `readyAtTick.clear();` trong `clearAll()` | Xoá dòng |
| `EngineServerRuntime.java` | 503 | `st.charges.resetCooldowns(player.getUUID());` | Xoá dòng; method `resetCooldowns(ServerPlayer)` **giữ lại** vì dòng 504-505 vẫn làm việc thật |
| `SkillEngineRulesTest.java` | 300, 307-308 | `cooldownRemaining`, `commitCooldown` | Migrate sang `SkillChargeTracker` |

Thêm: `press()` dòng 29-31 và `release()` dòng 45-47/54-56 phải bỏ nhánh `COOLDOWN`. Sau đó `PressOutcome.COOLDOWN` và `ReleaseOutcome.COOLDOWN` không còn được sinh — nhưng **giữ enum** vì `EngineServerRuntime:672` vẫn tham chiếu `ReleaseOutcome.COOLDOWN` (nhánh chết, không compile lỗi).

**Tác động hành vi: không đổi.** Hiện `commitCooldown` không bao giờ được gọi, nên `readyAtTick` luôn rỗng và cả 3 nhánh `COOLDOWN` đã là dead code từ trước. Đây là dọn dẹp thuần, không phải sửa lỗi. Nên hạ ưu tiên E‑C1 xuống thấp hơn R‑C1/R‑C2 — nó không chặn crash nào.

### 3.2 E‑H2 — cần chạy log-only trước khi bật throw

Đây là thay đổi có blast radius lớn nhất kế hoạch. Cơ chế thất bại hiện tại rất xấu: `SkillCatalog.loadFromResources` bọc `try { parseSkill } catch (Exception ex) { LOGGER.warn(...) }` — một `IllegalArgumentException` mới sẽ khiến **skill biến mất khỏi game**, chỉ để lại một dòng warn, và `defaultSkill()` âm thầm rơi sang skill khác.

Đề xuất 2 bước:
1. **Log-only:** thêm tham số `strict` mặc định `false`; ở chế độ này `opt*` ghi nhận vi phạm vào một list rồi vẫn trả default. Chạy `:test` + `:runClient` để lấy danh sách thật.
2. **Bật throw** sau khi đã sửa hết JSON vi phạm, và đổi `SkillCatalog` để phân biệt "file hỏng" (bỏ skill + log ERROR) với "file thiếu" (im lặng).

Nếu bật throw ngay, rủi ro là 5 skill ship sẵn mất khỏi game mà không ai biết cho tới khi chơi thử.

### 3.3 C‑H2 — khoá định danh phải khớp chính xác

Nếu khoá `(slot, visit, seq/arcId/pulse)` sai, triệu chứng là **nội suy snap thay vì lerp** — regression thị giác im lặng, không crash, và cả `CoreNextZeroAllocationTest` lẫn test hiện có đều không bắt được (vì chúng chỉ đo allocation và đếm phần tử).

Cần thêm test khẳng định: sau `copyFrom`, không tồn tại hai strip nào trùng khoá; và với một fixture có 2 strip cùng `slot` nhưng khác `seq`, phép nội suy ở `alpha=0.5` cho kết quả là trung bình cộng của hai frame, không phải copy.

---

## 4. Mục bị bỏ sót

| Mã | Mức | Nội dung | Vì sao nên thêm |
|---|---|---|---|
| **R‑H7** | **HIGH** | `VdfAssetCatalog.reload` parse toàn bộ `.vdf.json` đồng bộ trên client main thread, giữ `static synchronized`; gọi từ nút UI Workbench và từ `F3+T`. | Là HIGH duy nhất trong review chưa có trong kế hoạch. Với pack vài trăm VDF, đủ để OS báo "not responding", và vì nút UI kích hoạt nên người dùng đọc là crash. Sửa rẻ: dùng `SimplePreparableReloadListener` như `SkillCatalog` đã làm. |
| C‑M1 | MEDIUM | `SkillSession.setParam` gọi `recordImmediate` → `inputs.subList(nextInput, size).clear()`, phá mọi input đã lên lịch phía sau; gọi lặp ở cùng effect time làm `inputs` phình vô hạn. | Đây là **list unbounded duy nhất** của `:core`, và `VfxPlayback` gọi `setParam` từ slider UI. Zero-alloc test không thấy vì không gọi `setParam` trong vòng đo. |
| C‑M3 | MEDIUM | `parseCurve(null)` trả `Curve.ONE` cho `alphaOverLife`/`densityOverLife` → hạt mặc định không fade, biến mất đột ngột. | Ảnh hưởng chất lượng mặc định của mọi VDF thiếu khai báo; sửa rất rẻ (thêm `Curve.alphaRamp()`). |
| C‑M4 | MEDIUM | `MAX_EMITTERS = 64` → `emitForElement` **return im lặng**; `rate` bị chặn ngầm theo `capacity` mỗi tick. | Kế hoạch chỉ xử lý pool scan (C‑M5), không xử lý **cắt im lặng**. Tác giả không biết mình mất emission. |
| R‑M | MEDIUM | Scratch static dùng chung (`STATUS_DETONATIONS`, `DETONATE_RULE_SCRATCH`, `VEC_SCRATCH`) tái nhập qua `hurtServer` → NeoForge damage event → re-enter. | Bug khó tái hiện, chỉ xuất hiện khi có mod khác hoặc reflect damage. |
| R‑M | MEDIUM | `FRAME_GEOMETRIES` là `ArrayList` static được nhét vào render state; hai lần extract trong một frame (chuyển dimension, screenshot) làm state thứ nhất trỏ vào list đã bị clear. | Cùng nhóm với R‑H6 nhưng khác cơ chế — R‑H6 là allocation, đây là aliasing. |
| R‑M | MEDIUM | `HudSync` full-state 16 field, không dedup, không revision; `recordControl` gửi 1 packet/lần, không bundle. | Ảnh hưởng băng thông, không phải correctness. Có thể gộp vào Đợt 3 cùng R‑H3 vì cùng đụng `VfxServerRuntime`. |
| M‑10 | MEDIUM | `/skill cast` và `/skill select` không gate quyền (chỉ `energy refill`/`cooldown reset` có `LEVEL_GAMEMASTERS`). | Bất kỳ ai cũng `/skill cast <id> 10` để full-charge. Đây là vấn đề an toàn, không chỉ chất lượng. |

---

## 5. Đề xuất điều chỉnh thứ tự

Kế hoạch hiện tại đặt E‑C1 (xoá dead cooldown) ở Đợt 1. Vì nó **không sửa lỗi nào đang hoạt động** (dead code từ trước, hành vi không đổi), nên hạ xuống Đợt 2 hoặc gộp vào đợt dọn dẹp, nhường chỗ Đợt 1 cho các mục chặn crash thật:

**Đợt 1 nên gồm:** R‑C1, R‑C2 (chặn crash server) → R‑H1, R‑H2, R‑H4 (leak vòng đời) → offsetSpace (đang lỗi trên asset ship sẵn) → R‑H8 (death spiral) → E‑H3, E‑H4 (sửa 1 dòng, rủi ro ~0).

**Đợt 1 nên thêm:** R‑H7 (HIGH, bị bỏ sót) — cùng nhóm "vá crash/treo" và chi phí thấp.

**E‑C1 chuyển sang Đợt 2**, cùng với E‑C3 (build gate) — hợp lý hơn về mặt chủ đề: cả hai là "làm sạch và khóa `:engine`".

---

## 6. Ghi chú về Đợt 3 (đo đạc)

Kế hoạch yêu cầu đo bằng `:runClient` @ 1920×1080 trên RTX 3050 Ti. Cần lưu ý đây là bước **cần người/GPU thật**, không tự động hoá hoàn toàn: `:runClient` mở cửa sổ đồ hoạ, cần driver và màn hình. Có thể chạy như background job và đọc log, nhưng phải xác nhận trong log đúng `gpu=NVIDIA GeForce RTX 3050 Ti Laptop GPU` và `size=1920x1080` trước khi kết luận — theo AGENTS.md §7.

Nếu máy hiện tại không có GPU đó (hoặc đang chạy qua RDP/headless), mọi số đo sẽ không hợp lệ và **không được** ghi vào báo cáo như kết quả chính thức.
