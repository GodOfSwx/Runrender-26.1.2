# RunRender — Tính năng & Hướng dẫn lệnh

Tài liệu tra cứu trực tiếp các hệ thống hiện có và cú pháp lệnh trong **RunRender** (Minecraft `26.1.2`, NeoForge `26.1.2.130`).

---

## 1. Tính năng hiện có

### 1.1 VFX Engine (`:core` và runtime phía client)
- **Định dạng VDF v2:** Schema tại `docs/schemas/runrender-vdf.schema.json`. Nạp tự động từ `assets/<namespace>/vdf/**/*.vdf.json` (hỗ trợ thư mục con; nạp lại bằng `F3+T`).
- **Mô phỏng 120 Hz + nội suy mượt:** `VfxPlayback` chia mỗi tick `0.05s` thành 6 substep (`MIN_VFX_FPS = 120`), nội suy liên tục theo `partialTick`, xoay 3D bằng quaternion SLERP (`FrameInterpolator.slerpBasis`).
- **Quỹ đạo Bézier:** `"parameterization": "ARC_LENGTH"` cho hiệu ứng đi quãng đường gần đều theo thời gian mà không đổi hình đường hay thời lượng. Chỉ áp dụng cho các đoạn Bézier nối liền (tối đa 64 đoạn); bỏ trường này giữ cách chạy cũ (`PARAMETRIC`). Đoạn đứng yên không lấy thời lượng; bảng lấy mẫu ưu tiên đoạn có sai số lớn. Không đổi quỹ đạo va chạm của skill phía server.
- **Hướng mesh khi đi theo Bézier:** `"orientationMode": "TRANSPORT"` giữ hướng xoay quanh tiếp tuyến khi đường lượn qua phương đứng. Bộ lấy mẫu tự tăng độ chi tiết ở đoạn đổi hướng nhanh. Có thể bật cùng `ARC_LENGTH` hoặc dùng nhịp cũ. Cần các đoạn nối liền, tối đa 64 đoạn. Không ảnh hưởng hướng va chạm hoặc animation nhân vật; hướng đi vẫn có thể đổi gấp ở góc gãy hoặc điểm quay đầu thật. Với đường khép kín 3D, hai đầu không nhất thiết cùng góc xoay.
- **Khép vòng Bézier 3D:** Đặt `"orientationMode": "TRANSPORT_CLOSED"` (viết hoa) để phân bổ góc xoay còn lệch theo quãng đường và khớp hướng cuối vòng với đầu vòng. Không đổi vị trí hay nhịp `PARAMETRIC`/`ARC_LENGTH`; dùng được với `mesh.followPathBetweenTicks`. Tối đa 64 đoạn nối liền. Đặt `p3` cuối trùng chính xác `p0` đầu; hai vectơ `p1 − p0` đầu và `p3 − p2` cuối phải cùng hướng (sai khác sau chuẩn hóa ≤ 10⁻⁷; điểm cuối lấy đúng khung đầu). Tránh tiếp tuyến bằng 0, điểm quay ngược đột ngột hoặc khúc cua quá gắt không thể chia nhỏ đủ trong giới hạn. Chế độ này không tự lặp phase hoặc làm mượt các góc gãy bên trong.
- **Đường cong vô hướng:** Dùng `"MONOTONE_CUBIC"` để làm mượt chuyển động khi đến đỉnh hoặc đổi chiều, không vượt quá khoảng giá trị của hai mốc kề nhau. Ví dụ, hạt đạt kích thước tối đa ở 40% tuổi thọ rồi thu nhỏ:

  ```json
  {"sizeOverLife":{"interpolation":"MONOTONE_CUBIC","keys":[[0,0],[0.4,1],[1,0]]}}
  ```

  Mỗi cặp là `[thời điểm, giá trị]`. Cần ít nhất hai mốc, thời điểm tăng **nghiêm ngặt** trong `[0,1]` (loader và PackLint kiểm tra thứ tự). Ngoài hai mốc đầu và cuối, giá trị được giữ ở đầu tương ứng. Hai mốc cho đường thẳng; nếu độ dốc quá lớn để biểu diễn, riêng đoạn đó dùng đường thẳng. Số đơn vẫn là hằng số; mảng cũ vẫn nội suy tuyến tính và cho phép lặp thời điểm để tạo bước nhảy.

  Áp dụng cho `sizeOverLife`, `alphaOverLife` của hạt, `widthOverLife` của ribbon và trail, `densityOverLife`, `scaleOverLife` của volume, `dissolveOverLife` của mesh (mọi giá trị phải nằm trong `[0,1]`) và trong biểu thức như `{"curve":{"interpolation":"MONOTONE_CUBIC","keys":[[0,0],[0.4,1],[1,0]]},"clock":"LIFE"}`. Không áp dụng cho `colorOverLife`.
- **Các loại hình học 3D:**
  - `MESH`: Nạp Wavefront `.obj` tĩnh trên GPU VBO (`GpuMeshCache`, Blinn-Phong + Fresnel rim + `uvScroll` + dissolve theo chiều cao `dissolveOverLife` / `dissolveEdgeWidth` / `dissolveEdgeColor` / `dissolveScale` + fallback vanilla neo chân cố định) hoặc primitive tích hợp (`CUBE`, `PYRAMID`, `SPHERE`, `CONE`, `CYLINDER`, `TORUS`, `ARC_BLADE`, `RING_SHELL`).
    Thêm `"followPathBetweenTicks": true` trong `mesh` để lấy lại vị trí/hướng trực tiếp trên Bézier giữa hai mẫu mô phỏng, tránh cắt góc và xoay sớm. Chỉ áp dụng cho mesh dùng Bézier không bật bám đất; pack cũ giữ nội suy mặc định.
  - `VOLUME`: Ray-marching 3D per-pixel trên GPU (`VolumeRaymarchPipeline`, tự chuyển Full-Res ↔ Half-Res theo độ phủ màn hình có hysteresis `18% / 12%`, lọc 4-tap `texelFetch` depth-aware bilateral, cắt biên giải tích/SDF). Hỗ trợ 9 hình khối: `SPHERE`, `CYLINDER`, `BOX`, `PLUME`, `FUNNEL`, `TORUS`, `GALAXY`, `SHOCK_SHELL`, `AURA`. Tự fallback sang CPU `VolumeSlicer` (cấp phát lười khi cần) khi dùng Iris/shader pack hoặc `/vdf shaders vanilla`.
  - `RIBBON`: Dải/ống 3D (`facing: TUBE`, `CROSS`, `SURFACE`, `ELEMENT`, `CAMERA`) với làm mượt spline sau nội suy (`RibbonSpline`), hỗ trợ `style` (`AUTO`, `SLASH`, `WIND`, `FLOW`, `BEAM`), `tubeSides`, `subdivisions`, `uvScroll`, `twist`, `edgeSoftness`, `widthOverLife`, `colorOverLife`.
    `ribbon.sampling` mặc định là `"THRESHOLD"`: giữ điểm quan sát khi cách điểm đã ghi gần nhất ít nhất `spacing`. Chọn `"DISTANCE"` để chia đều theo độ dài đường gấp khúc nối các vị trí đã quan sát. Ví dụ, `"ribbon":{"sampling":"DISTANCE","spacing":0.14,"maxPoints":48,"lifetime":0.6,"facing":"TUBE"}` đặt điểm cách nhau 0,14 block dọc đường, chuyển phần dư sang đoạn kế tiếp. Tuổi điểm tính từ lúc đi qua mốc, pháp tuyến được nội suy; màu nền vẫn dùng giá trị mới nhất cho cả dải trước khi nhân với `colorOverLife`.

    Đầu dải trong mẫu mô phỏng có thể ở sau vị trí hiện tại dưới một khoảng `spacing`. Nếu đổi hướng giữa hai mốc, đường nối có thể cắt góc; giảm `spacing` để mô tả sát hơn. `maxPoints` và `lifetime` vẫn giới hạn số điểm giữ lại. Khi vòng đệm bị ghi đè hết, nội suy đầu dải chỉ có thể nối thẳng qua phần đã mất. Đây không phải tối ưu FPS: số điểm có thể tăng.

    Khi gặp khoảng trống đã dò thấy với `ground.whenMissing: "HIDE"`, đổi vị trí lúc làm mới mà không tăng thời gian, hoặc cần **hơn 16 điểm mới giữa hai lần quan sát**, dải bắt đầu lại từ vị trí hợp lệ tiếp theo với khoảng cách UV bằng 0. Nếu dải thường xuyên đứt vì đi quá nhanh, hãy tăng `spacing`. Không dò thêm địa hình cho từng điểm nội suy, không tự phát hiện mọi lần dịch chuyển tức thời giữa hai bước. Không áp dụng cho `emit.particle.trail`.
  - `ARC`: Tia điện 3D phân nhánh (`SPHERE`, `CYLINDER`, `CONE`, `AXIAL`, `RADIAL`, `surfaceFollow`, đổ nhiệt lõi trắng-xanh).
  - `DISTORTION`: Vòng sóng khúc xạ framebuffer (`DistortionPipeline`, tán sắc R/G/B).
  - `PARTICLE`: Hệ hạt 3D mesh/sprite hỗ trợ `vortex`, `bounce` (nảy địa hình & mặt block), `terrainTint`, `terrainTexture`, `trail`.
    `emit.particle.space: LOCAL` xoay độ lệch lúc sinh và vận tốc ban đầu theo hướng neo VFX; `WORLD` dùng trực tiếp trục thế giới cho hai giá trị đó. Hạt đã sinh không đi theo neo. `emit.motion.accel` luôn theo trục thế giới, nên `[0,-9.8,0]` luôn hướng xuống dù hiệu ứng quay.
    Giới hạn mô phỏng trên mỗi hiệu ứng (kiểm tra ngay khi nạp VDF và bằng PackLint): trong mỗi phase, tổng `burst` và tổng `particle.capacity` không vượt quá 4.096 cho từng loại. `capacity` mặc định là 64, nên 64 emitter mặc định vẫn vừa một pool. `burst` có thể lớn hơn `capacity`. Mỗi `particle.trail.maxPoints` nằm trong khoảng 2–256 (mặc định 20). Pool dùng chung lấy tổng capacity lớn nhất giữa các phase (tối thiểu 32) nhân số điểm vệt lớn nhất toàn VDF (tối thiểu 2), tối đa 65.536 ô. Đây là giới hạn bộ nhớ mô phỏng, không phải ngân sách vẽ mỗi khung hình.
    `emit.ratePlacement` mặc định là `"ENDPOINT"`: các hạt sinh cùng bước dùng chung điểm cuối. Chọn `"BIRTH_TIME"` để lấy mẫu `path` và `offset` tại lúc mỗi hạt từ `rate` đến hạn. Ví dụ, với `"emit":{"rate":240,"ratePlacement":"BIRTH_TIME","particle":{"capacity":64,"lifetime":0.25}}` trên đường thẳng 24 block/s, tại 120 Hz hai hạt mỗi bước cách nhau 0,1 block thay vì trùng nhau (không độ tản, vận tốc hạt bằng 0).

    Chỉ thay đổi **vị trí sinh**: vẫn lấy `rate` một lần ở cuối khoảng hoạt động trong bước, không tăng số bước, không cộng tuổi hay mô phỏng trước khi xuất hiện. Khi vượt `capacity` trong một bước, giữ các lần sinh gần cuối nhất, không dồn sang bước sau. Dùng neo hiện tại cho cả nhóm, không nối qua lần dịch chuyển neo. `burst`, phần tử bám địa hình (`ground.enabled`) và hạt lấy texture từ block (`emit.particle.mesh.terrainTexture`) vẫn dùng điểm cuối để giữ cách dò mặt đất và thứ tự sinh số ngẫu nhiên. Chi phí lấy mẫu tăng theo số hạt thực sự sinh từ `rate`.

    Trong `emit.motion`, `"shape": "RING_STRATIFIED"` chia lần phát `burst` theo góc, thêm lệch nhỏ theo seed. Giữ cách lấy bán kính và kiểu phát liên tục bằng `rate` của `RING`. Mỗi burst giữ đủ các góc trong giới hạn pool ở thời điểm phát; hạt phát sau vẫn có thể thay thế hạt cũ. Không đổi gameplay.
  - `PLANE`, `RADIAL`, `BEAM`, `BILLBOARD` (chỉ nên dùng cho chi tiết phụ trợ nhỏ).
- **Ngân sách đồng bộ (`SyncedVfxBudget`):** Giới hạn số VFX đồng bộ từ server hoạt động đồng thời và số lượng tạo mới mỗi tick, ưu tiên theo khoảng cách và độ quan trọng.
- **Phát lại VFX khi vào vùng theo dõi:** Server giữ tối đa 64 lệnh theo thời gian cho mỗi VFX. Các lần ghi liền nhau của cùng tham số trong cùng tick được gộp. Nếu vượt giới hạn, các lệnh cũ nhất bị bỏ và người vào muộn có thể thấy hình khác người đã theo dõi từ đầu. Pose beam và điểm bám thế giới vẫn đồng bộ theo giá trị mới nhất, không nằm trong lịch sử này.
- **Hiệu ứng gắn thế giới & thực thể (0 custom shader):**
  - **Ground Decal bám địa hình (`0.5×0.5`):** Ôm sát bậc thang, slab và mặt đứng (`crater`, `rune`, `frost`).
  - **3D Block Debris:** Mảnh vỡ 6 mặt lấy trực tiếp texture block tại điểm va chạm, mô phỏng nảy 120 Hz.
  - **Dynamic Light Pool:** Vùng sáng mềm chiếu xuống mặt đất cho VFX phát sáng.
  - **Weapon Swing Trail & Entity Tether:** Vệt chém 3D 120 Hz bám tay (`slash`, `reverse`, `thrust`) và dây nối 2 thực thể (`chain`, `lightning`, `bind`).
  - **Entity Status Overlay:** Lớp phủ trạng thái bám trực tiếp lên xương/model mob & người chơi (`BURN`, `FROST`, `SHOCK`, `POISON`, `SHIELD`, `CURSE`).
  - **Camera & Screen Feedback:** Camera trauma shake theo khoảng cách, Screen Juice (Vignette + Impact Flash, tắt/bật bằng `/vdf juice`).
- **Tương thích Shader Pack / Iris:** `ShaderPackCompat` tự phát hiện Iris đang chạy shader pack để chuyển sang nhánh render vanilla, hoặc ép chế độ qua `/vdf shaders`.

### 1.2 Skill Engine (`:engine` và runtime phía server)
- **Định nghĩa data-driven v2:** Schema tại `docs/schemas/runrender-skill.schema.json`. Nạp từ datapack `data/<namespace>/skills/*.json`, `skill_passives/*.json`, `skill_reactions/*.json` và cấu hình `skill_engine.json`.
- **ID VDF trong định nghĩa skill:** Nếu trường cho phép viết ngắn, `bolt` được hiểu là `runrender:bolt` trên cả server và PackLint. Nếu pack cũ dựa vào mặc định `minecraft:`, ghi rõ `minecraft:bolt`. Quy tắc này không áp dụng cho tag sát thương hoặc các ID registry khác.
- **Signal nhả tụ lực:** Với kỹ năng tụ lực `STRAIGHT` (không dùng combo hay sustain), đặt `vfx.release_signal` ở phase mà VDF có thể đi tới từ `initial_phase` trước khi nhả. PackLint báo lỗi nếu không có đường tới phase nhận signal và cảnh báo nếu đường sớm nhất vẫn đến sau mốc `auto_release_at_max`. Các nhánh signal khác được tính là có thể xảy ra; kiểm tra này không đảm bảo mọi thời điểm nhả đều trùng phase nhận signal trong game.
- **Cơ chế thi triển:** Hỗ trợ tap/hold charge, đa stage (`stages[]`), chuyển stage theo `on_hit` / `on_kill` / `on_block_hit` / `on_ground_hover` / `on_expire` (hỗ trợ nhánh có điều kiện `when` đánh giá từ đầu đến cuối), combo nhiều bước kèm input buffer, `TOGGLE` chạy nền, `CHANNEL` giữ liên tục, recast window (chỉ tiêu lượt khi thi triển thành công, hoàn năng lượng nếu thất bại), charge stack.
- **Mở rộng stage:**
  - `spawn_pattern.count`: số nguyên `1..32` hoặc biểu thức động (`charge_ratio`, `caster.stacks(...)`, `nearby_targets`, `nearby_radius`). Khi chuyển stage, cả nhóm phải vừa giới hạn của stage đích, tính cả instance được tái sử dụng. Nếu không đủ chỗ tại thời điểm chuyển, phiên stage kết thúc trước khi tạo hoặc xếp hàng các slot mới. Slot có độ trễ vẫn được kiểm lại khi đến lượt phát.
  - `clone_self`: tự tách bản sao theo `every_distance` / `every_ticks` (áp dụng cho `STRAIGHT`, `GRAVITY`, `ARC`, `TERRAIN_FOLLOW`, tùy chọn `split_vfx_asset`).
  - `caster_echo`: phân thân ở cấp skill (`REPEAT_STRIKE` đánh bồi, `SUPPORT_HEAL` hồi máu trong tầm; tối đa 1 phân thân/người chơi).
- **Quỹ đạo & dò mục tiêu:** `STRAIGHT`, `GRAVITY` (có `hover_height` / `stop_at_hover`), `ARC_BEZIER`, `TERRAIN_FOLLOW`, `ORBIT`, `STATIONARY`, `CASTER_ATTACHED`, `LINKED_TETHER`; xuyên mục tiêu (`pierce_entities`, `rehit_on_reentry`), nảy block (`max_bounces`), dẫn đường (`homing`), chọn mục tiêu top-k bằng heap tái sử dụng (`TargetSelector`), lập chỉ mục tương tác stage theo dimension (`StagePairIndex`).
- **Chiến đấu & trạng thái:** Sát thương, hồi máu, khiên hấp thụ, đẩy/kéo/hất, tường chặn, miễn sát thương có điều kiện (`damage_immunity`: `on_cast`, `on_incoming_hit`, `always_active`, `energy_per_damage`), hệ thống status (`STUN`, `SILENCE`, `ROOT`, DoT, modifier), passive theo hook (`ON_HIT`, `ON_KILL`, `ON_OVERKILL`...), status reaction.
- **Animation nhân vật tùy chọn (PAL):** Block `animation` trong skill JSON (`windup`, `active`, `cancel_on_interrupt`) đồng bộ qua `SkillPosePayload`. Tự kích hoạt khi cài **Player Animation Library** (tùy chọn, không bắt buộc; no-op an toàn khi không cài). Clip đặt trong resource pack `assets/<namespace>/player_animations/*.json`. Với `CHANNEL`/`TOGGLE`, thời gian duy trì, hao năng lượng định kỳ và lượt lặp bắt đầu sau khi lấy đà xong. Hủy trước khi phát sẽ hoàn chi phí ban đầu và không tính hồi chiêu. Tín hiệu PAL `active` chỉ gửi một lần, không phát lại theo từng lượt lặp. Nếu chỉ khai báo `windup`, pose đó dừng khi hết lấy đà, kể cả clip lặp, giữ khung cuối hoặc dài hơn pha lấy đà. Khi máy chủ và máy khách hỗ trợ tín hiệu chuyển pha mới, nếu máy khách thiếu clip `active` thì chỉ dừng đúng pose `windup` của lần cast đó.
- **Nạp catalog.** Server giữ catalog đang chạy nếu nạp lại gặp lỗi. ID phải duy nhất trong từng nhóm skill, passive và reaction. ID passive viết ngắn như `buff` tương đương `runrender:buff`, kể cả trong `passive_ids` và `default_passives`; dùng ID đầy đủ cho namespace khác. Cấu hình và cả ba nhóm dùng chung giới hạn 4.096 tài nguyên, 1 MiB mỗi tệp và 16 MiB tổng JSON. Chuỗi `extends` có độ sâu tối đa 32. Client nhận tối đa 256 skill chơi được.
- **Đồng bộ với client.** Giới hạn 128 đơn vị UTF-16 áp dụng cho ID skill, passive, reaction, tên hiển thị skill và passive, `default_skill`, tín hiệu VFX và `charge_param`. Tên tham số chiều dài `length_param` trong gói khởi tạo beam và tether có giới hạn 64 đơn vị UTF-16.
- **HUD, Aim Preview & Vòng kỹ năng ghim:** Skill Dock + Passive strip, chỉ báo ngắm địa hình, Skill Wheel (`G`) có mục ghim **★** (tối đa 8 skill, `F` hoặc chuột giữa để ghim/bỏ ghim, `Tab` chuyển mục, `PgUp`/`PgDn` chuyển trang, lưu cục bộ tại `config/runrender-wheel-favorites.txt`).

### 1.3 Công cụ phát triển, Linter & Profiling
- **Thời lượng phase VDF:** Bỏ trống `duration` hoặc đặt `0` để lấy mốc kết thúc muộn nhất của các phần tử. Đồng hồ phase dùng tối thiểu `0.05s` cho mốc `COMPLETE` hoặc tự kết thúc, nhưng `TIME` hay `SIGNAL` có thể chuyển pha sớm hơn. Mốc tối thiểu này không kéo dài thời gian hiển thị của phần tử. Ví dụ: phase và phần tử cùng dài `0.02s` thì phần tử hết ở `0.02s`, còn `COMPLETE` xảy ra ở `0.05s`.
- **VFX Workbench (`F8` hoặc `/vdf ui`)** đặt các nút phát, tua từng tick, dừng, phát lại và lặp bên trái. Chọn pha phía trên timeline để khóa riêng pha đó. Chọn **Toàn bộ** hoặc bỏ **Khóa** để trở về đầu hiệu ứng. Rê chuột lên tên hiệu ứng ở góc dưới trái để xem thời gian pha, số hạt và số quad thể tích.
  - Nhấn `/` để mở tìm kiếm. Có thể ghim VFX, lọc danh sách, tải lại VDF hoặc thu gọn bảng bằng nút **−**.
  - Từ trên xuống, ba nút bên phải chuyển giữa **1 VFX** và **Nhiều VFX**, mở **XYZ** để chỉnh tọa độ, góc quay, điểm bám và mốc 3D, rồi bật/tắt **Thông số** (Perf HUD). Nút cuối dùng chung trạng thái với `/vdf perf on` và `/vdf perf off`, kể cả sau khi đóng F8.
  - Nếu VDF có khai báo tham số, nhấn **A/B** ở đầu bảng VFX để chỉnh giá trị và so sánh hai bộ tham số tại cùng pha và thời điểm. Nhấn `Esc` để quay về danh sách từ bảng A/B hoặc XYZ.
- **Khi nhiều VFX xuất hiện cùng lúc**, client ưu tiên chỉ báo ngắm và hiệu ứng gắn vào thực thể, sau đó xét các phiên VDF từ gần đến xa. Khi vẽ, các phiên vẫn xếp từ xa đến gần để pha màu trong suốt. Giới hạn áp dụng cho phần hiển thị. Mô phỏng 120 Hz và xử lý kỹ năng trên server vẫn tiếp tục.
- **Mỗi lần dựng cảnh** dùng chung tối đa 288.000 đỉnh quy đổi, 16.384 hạt được xét, 512 lượt vẽ mesh GPU, 32 thể tích raymarch, 8.192 quad khói mềm và 8.192 quad biến dạng. Distortion không thể vẽ không tốn ngân sách. Khói vượt hạn raymarch chuyển sang lát cắt ít chi tiết nếu còn chỗ. Dải sáng và tia điện chỉ nhận hoặc bỏ nguyên từng đoạn. Nếu vượt mức, client có thể lược bớt hình ở xa. Với hơn 1.024 hình tròn ước tính, hình nhỏ có thể giảm từ 32 xuống 16 đoạn. Trên 2.048 hình, đĩa đặc nhìn từ xa có thể giảm còn 8 đoạn.
- **Bật `/vdf perf on`** để xem FPS, thời gian CPU, GPU và cấp phát heap. CPU tính cả khâu dựng hiệu ứng địa hình và hiệu ứng gắn thực thể. GPU p95 chỉ tính các lượt mesh, distortion, raymarch và khói mềm đã đo, không phải toàn bộ GPU của Minecraft. `LOD` đếm hình tròn đã giảm độ chi tiết. `Giới hạn VFX` cho biết có thành phần bị giới hạn trong khung đo, kèm số đỉnh quy đổi đã dùng. `Cắt` chỉ đếm quad bị từ chối tại bước tạo hình, không bao gồm các phiên đã bỏ qua từ trước.
- **Giới hạn ribbon VDF:** `maxPoints` tối đa 8.192 (ribbon nâng cao vẫn là 128). Loader và PackLint từ chối nếu số vòng đệm `max(8, 2 × số ribbon trong mọi phase)` nhân sức chứa `max(8, maxPoints lớn nhất)` vượt 65.536 điểm cấp phát. Đây là giới hạn mô phỏng, không phải giới hạn số đỉnh trên mỗi frame. Nếu vượt, hãy giảm số điểm hoặc tách thành nhiều VDF.
- **Nạp VDF trên client** dùng cùng giới hạn với PackLint, tính theo số byte JSON sau giải nén. Khi quét toàn bộ, client xét tối đa 8.192 tệp theo thứ tự namespace và đường dẫn. Tệp lỗi được đánh dấu trong Workbench. Khi nạp lại một VDF riêng lẻ, client trừ kích thước bản cũ trước khi kiểm tra bản mới và giữ bản cũ nếu nạp thất bại. Play trong Workbench và lệnh preview vẫn đọc asset hiện tại; nếu nội dung không đổi, chúng dùng lại định nghĩa đã biên dịch (kể cả bảng đường cong) và chỉ tạo phiên phát mới.
- **PackLint.** Dùng `.\gradlew.bat :packlint:lintRunRenderPack "-PpackDir=<thư mục>"` để kiểm tra cú pháp và liên kết VDF của skill, passive và reaction. `check` cũng kiểm tra pack tích hợp. Bỏ `-PpackDir` để kiểm tra pack tích hợp trong `src/integrationTest/pack`. PackLint áp dụng giới hạn của server cho `data/` và tính riêng tối đa 8.192 VDF, 8 MiB mỗi tệp và 64 MiB tổng VDF trong `assets/`. Khi ghép nhiều pack, server tính giới hạn trên toàn bộ catalog sau khi ghép.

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
| `/vdf shaders off` | Tương đương `/vdf shaders vanilla`. Tắt shader riêng của RunRender, Volume vẫn có thể dùng lát cắt CPU. |
| `/vdf volume [on\|off]` | Bật/tắt vẽ Volume, gồm raymarch, soft volume và lát cắt CPU. |
| `/vdf lightpool [on\|off]` | Bật/tắt vùng sáng VFX chiếu xuống địa hình. |
| `/vdf minimal [on\|off]` | Tạm tắt cả shader riêng, Volume và Light Pool. Dùng `off` để trở về các lựa chọn riêng. Bỏ đối số để xem trạng thái. Các lựa chọn chỉ áp dụng trong phiên client, giữ nguyên mô phỏng, shader pack bên ngoài và HUD. |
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
| `/skill cast [skill] [chargeSeconds]` | OP cấp 2 | Thi triển trực tiếp skill đang chọn hoặc theo ID (`chargeSeconds`: `0.0..10.0`, mặc định `0.75`). Không ghi đè kỹ năng đang lấy đà. |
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
- **Player Animations (resource pack, PAL tùy chọn):** `assets/<namespace>/player_animations/*.json`. PackLint mặc định không kiểm clip vì resource pack khác có thể cung cấp clip. Thêm `-PcheckPalClips=true` vào lệnh `:packlint:lintRunRenderPack` (CLI: `--check-pal-clips`) để cảnh báo nếu `animation.windup` hoặc `animation.active` không có trong thư mục đang kiểm. ID Bedrock/Blockbench lấy namespace của resource pack và key trong `animations`, không lấy tên file. Với định dạng PlayerAnimator cũ, kiểm theo tên do PAL chuẩn hóa hoặc UUID khai báo; không kiểm UUID do PAL tự sinh, keyframe hay việc phát trong game. Cảnh báo không làm lệnh thất bại.
- **Custom shaders:** `src/runtime/resources/assets/runrender/shaders/core/` (`distortion`, `gpu_mesh`, `soft_volume`, `volume_raymarch`, `volume_composite`).
- **Skill datapack:** `data/<namespace>/skills/`, `skill_passives/`, `skill_reactions/`, `skill_engine.json` (bản mod không kèm sẵn skill mẫu).
- **JSON Schemas:**
  - `docs/schemas/runrender-vdf.schema.json`
  - `docs/schemas/runrender-skill.schema.json`
