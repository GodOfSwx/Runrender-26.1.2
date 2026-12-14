# RunRender 26.1.2: rà soát Core, Engine và Runtime

**Mã được rà:** `e8cbe7a7a39a91b3f09447d6b322cd7002a8729e` trên `main`. Nhánh này chỉ ghi báo cáo; không có sửa runtime, không mang theo bộ chia mesh thử nghiệm, benchmark probe hay tối ưu xoay mesh. Bốn lượt rà độc lập bằng Astra 6.3 xhigh: Core, Engine, Runtime và phản biện liên lớp.

## Kiến trúc hiện tại

```text
Data pack → Runtime/SkillCatalog → Engine (compile + luật skill)
                       ↓
              CastCoordinator → StageRunner → VfxServerRuntime
                       ↓
           START / SIGNAL / SET_PARAM / pose qua mạng
                       ↓
Resource pack → Runtime/VdfAssetCatalog → Core (parse + mô phỏng)
                       ↓
             SkillSession 120 Hz → snapshot → nội suy
                       ↓
          Runtime/VfxGeometry → ngân sách khung → GPU / vanilla
```

Core và Engine là hai thư viện JVM độc lập, **không gọi lẫn nhau**. Runtime thực thi luật Engine ở server, sở hữu tác động gameplay và chỉ đồng bộ những gì client cần cho hình ảnh. Core phía client mô phỏng trên đồng hồ hiệu ứng; không quyết định va chạm, sát thương hay trạng thái gameplay. PackLint và audit client dùng cùng các kiểm tra tham chiếu trong `SkillVdfContracts`. Kiểm tra biên phụ thuộc nằm trong `core/build.gradle` và `engine/build.gradle`; không có lý do nhập hai module vào nhau.

Điểm yếu tập trung ở các hợp đồng: mốc tick server ↔ thứ tự sự kiện của Core, timeline mô phỏng ↔ preview, hình học nội suy ↔ culling, và schema ↔ luật hết hạn trong Runtime.

## Ưu tiên sửa

| ID | Phần | Phát hiện và mức bằng chứng |
|---|---|---|
| A1 · P1 | Engine → Runtime: vòng đời beam | Cấu hình `CASTER_ATTACHED + RAY_CAPSULE` bỏ cadence hoặc dùng `DELAYED_CONTACT` được parser/validator chấp nhận. Runtime đặt `cadence=null`, nhánh beam không kiểm `endTick`, nên stage có thể tiếp tục giữ slot trong khi người cast vẫn kết nối và hiệu ứng đã hết. Parser đã kiểm trên JVM; cần GameTest để khóa hành vi. |
| A2 · P1 | Core → Workbench: tín hiệu đúng biên pha | Mô phỏng live đi vào pha mới rồi nhận tín hiệu; seek phát tín hiệu trước chuyển pha tự động nên bỏ lỡ hoặc rẽ nhầm. Hai lượt kiểm độc lập trên Core thật, gồm mô hình 6 substep/tick và restore preview. |
| A3 · P1 | Server → client: lịch sử tham số | Với rate mặc định 0, tick 2 đặt 120, tick 8 đặt lại 0, ở 0,5 s client live có 36 hạt còn replay vào muộn có 0, dù hai bên cùng có rate 0. Probe dùng đúng thuật toán rút gọn cùng Core thật; chưa xác nhận hai client Minecraft. |
| A4 · P2 | Engine → HUD: reload năng lượng | Sau khi tiêu 80/100 và giữ regen 0 qua tick 100, đổi regen thành 1 tại tick 100 cho năng lượng tăng ngay từ 20 lên 100 do áp tốc độ mới hồi tố. Tái hiện bằng JVM. |
| A5 · P2 | Core → Runtime: frustum và Bézier | Với `followPathBetweenTicks`, các điểm substep có thể ở ngoài frustum, trong khi mẫu nội suy giữa chúng ở trong vùng nhìn. Core tái hiện một đường có tất cả điểm biên ở z=+10 nhưng trung điểm z=−5; kiểm tra frustum chạy trước lấy mẫu đường thật. Chưa xác nhận hình ảnh client. |
| A6 · P2 | Địa hình dùng chung | Mặt block đúng giới hạn dưới bị bỏ sót; slab thấp hơn giới hạn có thể được trả về. Probe hàm tìm cột xác nhận cả hai. Tác động tới aim/preview và VFX bám địa hình; chưa xác nhận trên block thật. |
| A7 · P2 | PackLint ↔ Runtime | Pack thử có ba VDF ID không tồn tại ở stage interaction, wall slam, và status của wall slam vẫn báo 0 lỗi. Runtime thực sự có đường đọc cả ba trường. PackLint thật đã tái hiện. |
| A13 · P1 | PackLint → Engine → Runtime: namespace VDF | Skill dùng `asset: "bolt"` và chỉ có `assets/runrender/vdf/bolt.vdf.json` qua PackLint, nhưng Runtime biến chuỗi thành `minecraft:bolt`, không phải `runrender:bolt`. Đã kiểm PackLint, preprocessor và bytecode Identifier của Minecraft 26.1.2; chưa chạy cast trên client. |

## Thiết kế sửa và tiêu chí nhận

### A1. Hợp đồng vòng đời beam

- Đọc `SkillStageReader.java:547–556`, `SkillStageSpec.java:158–176`, `StageInitializer.java:490–510` và `StageMotionStepper.java:254–308`.
- Chốt riêng ca beam có trì hoãn hữu hạn, beam cast một lần, và beam sustain. Không áp cùng quy tắc hết hạn cho mọi trường: `STATIONARY` có trường hợp chủ ý tồn tại. Nếu loại cadence chưa được hỗ trợ, báo lỗi rõ lúc nạp thay vì âm thầm giữ stage.
- GameTest: beam trì hoãn 4 tick; beam bỏ cadence; thử cast lại với giới hạn mỗi caster là 1 sau mốc hết hạn; beam sustain hợp lệ không bị cắt sớm. Giữ thứ tự tick khi hủy/hoàn tiền.

### A2. Thứ tự input ở chuyển pha

- `SkillSession.java:219–228,282–297,345–360,544–553`; đường người dùng qua nút Sig hoặc `/vdf signal` và seek ở `VfxPlayback.java:546–555,578–579`.
- Hai lần tái hiện: với A 0,50s COMPLETE→B, B SIGNAL→C, seek 0,55s lại ở B; với A 0,10s thêm SIGNAL cùng tên đi tới D, replay rẽ D khi live đã vào C. Restore preview cũng có thể thất bại.
- Giữ ưu tiên hiện tại cho lệnh đã lên lịch trước biên. Với input live, lưu pha/lần thăm và thứ tự tại mốc đồng hồ; dùng chung quy tắc cho tick, seek, timeline và restore. Không chỉ lưu tên pha, không đảo thứ tự toàn cục. Khi pack reload khiến cấu trúc lần thăm không còn hợp lệ, trả kết quả restore rõ ràng, không để một input cũ chặn hàng đợi.
- Test cả `COMPLETE`/`TIME`, pha lặp, tín hiệu cùng tên, param liền trước/sau và `tick`/`tickBuffered`/seek.

### A3. Lịch sử điều khiển cho watcher mới

- `VfxServerRuntime.java:422–441,468–478,503–519,612–616`; `VfxPlayback.java:319–320,362–370`. Hiện gộp `SET_PARAM` cùng tên qua mọi tick, kể cả khi giá trị cũ đã thay đổi số hạt sinh. Fixture server hiện khóa chính sách gộp này.
- Không chỉ tăng cap 64 và không chỉ gửi giá trị mới nhất. Phân biệt tham số được lấy mẫu bởi mô phỏng/điều kiện với cập nhật trạng thái hiển thị có thể gộp; bảo toàn mốc/chuyển pha trong cửa sổ hỗ trợ, công khai chính sách xấp xỉ sau khi đầy. Không gộp qua barrier có thể quan sát giá trị cũ. Xác nhận beam/tether cập nhật liên tục không đẩy mất tín hiệu quan trọng.
- Test so trạng thái pha, tham số, số hạt và snapshot từ live với start muộn ở nhiều tick, kèm ca đầy lịch sử; sau đó kiểm hai client đổi chunk/tracking. Tách bản sửa A2/A3, chia sẻ fixture so live vs replay.

### A4. Reload năng lượng

- `EnergyPool.java:37–46,145–154,169–178`, `EngineServerRuntime.java:90–106,234`, `EngineHudSync.java:188`.
- Chốt pool đến tick reload bằng tốc độ cũ kể cả khi regen bằng 0, rồi áp tốc độ và trần mới. Dùng đồng hồ cùng miền, phân biệt người đang hoạt động và pool đã đóng băng.
- Test ví dụ 20 ở tick 100, 21 ở tick 101; thêm đổi trần, regen dương→0 và sau login/reload. Không giải quyết bằng cách sửa công thức HUD.

### A5. Culling trước nội suy chính xác

- `VfxPlayback.java:667–672,690–700,739`; `FrameInterpolator.java:65–71,100–112`.
- Bước an toàn: không reject mesh chạy đường chính xác nếu chưa chứng minh bound bảo thủ, hoặc mở rộng bound theo miền của đoạn cong đã biến đổi đúng hệ tọa độ. Không tắt culling cho mọi VFX.
- Test mẫu lệch góc và đường cong gấp; so đường legacy và số lượng draw. Client kiểm hiệu ứng đi vào/ra frustum với camera xoay.

### A6–A7. Hàm dùng chung và xác thực pack

- `TerrainColumnSearch.java:65,71–83,89–99`; nơi gọi `SkillAimQueries.java:499`, `LevelTerrainSampler.java:100`. Probe cho top 10, refY 11, maxDrop 1 → NaN; 1,00001 → 10; slab top 10,5, refY 10,54, maxDrop 0,01 → 10,5. Dùng lượng dung sai đối xứng đã định nghĩa ở cả hai nhánh tìm; thử Y âm, full block, slab và hai đầu biên.
- `SkillVdfContracts.java:61–68,106–146`; `PackLint.java:59–63`; đường dùng `StageInteractionRunner.java:353–357`, `DisplacementService.java:350–354,375–376`. Thêm kiểm tra tại shared, gồm displacement lồng; test thiếu ID, ID hợp lệ và ID tùy chọn để tránh dương tính giả. Không đưa dữ liệu asset client vào quyền quyết định gameplay của server.
- **A13**: `SkillVdfContracts.java:49–54` dùng `CatalogIds.qualify`; `StageInitializer.java:61` → `EngineHudSync.java:78–82` → `EngineServerState.java:517–528` dùng `Identifier.tryParse` mặc định `minecraft:`. Chuẩn hóa riêng ID VDF tại biên Runtime theo cùng quy tắc, giữ namespace tường minh, chứng minh không đổi damage tags và ghi migration cho pack dựa vào mặc định `minecraft:`.

## Các lỗi gameplay và thuật toán bổ sung

| ID | Phát hiện | Kiểm chứng và hướng sửa |
| --- | --- | --- |
| A8 · P1 | **RING → ORBIT đếm góc hai lần.** Ring 4 slot từ 30° cho 30°, 210°, 30°, 210° thay vì bốn vị trí. | Probe JVM với thuật toán Engine. SpawnPatternCalculator.java:87–102 quay hướng rồi trả cả góc; StageRunner.java:322–339 truyền cả hai; StageInitializer.java:405–432 lại cộng góc, rồi gửi pose đó cho VFX. Tính đúng một lần, test n=2/3/4/6, cung không tròn đủ, khởi tạo trực tiếp và chuyển stage. Đây không phải mất cụm do quota GPU. |
| A9 · P1 | **DOT mất nhịp cuối khi refresh đúng lúc hết hạn.** Duration=interval=20 và refresh mỗi 20 tick không tạo pulse; 19 tick vẫn đều. | StatusTracker thật, đúng thứ tự gọi của server. StatusTracker.java:110–114,182–195 thay bản ghi trước khi nhịp cuối được lấy; EngineServerRuntime.java:230–232 chạy stage trước status. Giữ pulse cuối đúng một lần với caster/stacks cũ; GameTest reapply trước, đúng và sau hạn. |
| A10 · P1 | **Tên mark rút gọn có thể bỏ mất ICD.** Hai hit liền: tên đầy đủ phát một lần, tên rút gọn phát hai lần. | Probe gate/tracker thật và lookup Runtime. StatusTracker.java:218–238 resolve alias ra ID của entry, CombatResolver.java:274–292,460–465 lại tìm rule theo key khác. Dùng cùng một rule/key từ bước nhận đến ghi ICD; test có/không consume và sau khi ICD hết. |
| A11 · P2 | **Ribbon bám đất dùng cao độ đã offset để dò mặt ở các điểm xen kẽ.** Trên mặt phẳng, offset 0,50 và maxDrop 0,25 cho 0 điểm xuất dù đầu ribbon hợp lệ. | Probe Core thật: offset 0 có 61 điểm THRESHOLD hoặc 76 DISTANCE. Tại SkillSimulator.java:211–215,280–283,312,397–426, tách cao độ dò mặt khỏi offset dùng khi vẽ. Kiểm cả hai chế độ, slab/dốc và khoảng hụt thật. RibbonSimulator.java:119–123,329–331,366–367: điểm lẻ kéo dài drain nhưng không tạo dải; không đổi vòng đời trong bản sửa tọa độ. |
| A12 · P3 | **ARC seed bị cắt hoặc tràn khi đọc.** Ngoài int64 có thể wrap; số thập phân rất sát một số nguyên có thể được nuốt. | Probe parser JVM. VdfJsonReader.java:656 → VdfValidator.java:95–101; dùng cách đọc số nguyên chính xác như seed emitter ở VdfJsonReader.java:756–769, đồng bộ cận ở schema, kiểm ±2^63 và phân số sát biên. |

**Bổ sung phản biện A3:** Một probe độc lập với param → signal → param trong cùng tick cũng cho burst kích thước 3 (live) và 1 (replay), dù cuối pha tham số bằng nhau. Beam/tether pose đã có đường trạng thái mới nhất riêng ở VfxServerRuntime.java:371–396, không lấp lịch sử 64 mục. Giữ sự phân tách này.

**Các quyết định cần thống nhất riêng:** hình phạt cooldown cho skill có cooldown gốc bằng 0; cửa sổ recast đúng một tick; quy tắc tái tạo VFX sau khi quá 64 sự kiện. Không đổi ngầm hành vi pack.

**P2, giả thuyết cần GameTest:** va chạm trực tiếp có thể được ghi nhận nhưng bỏ mục tiêu khi `hit_radius > 1`, `detector.radius=0` và tắt chain. `SkillAimQueries.java:563–577` quét AABB đã nới; `StageDetectorRunner.java:106–126,802–819` lại chỉ tìm ID trong hộp tại điểm chạm. Kiểm fixture bán kính 0,5 và 2; nếu đúng, resolve mục tiêu trực tiếp theo ID với cùng bộ lọc thay vì nới vùng splash.

## Runtime: các việc tách riêng

| Mức | Phát hiện | Bước xác nhận |
| --- | --- | --- |
| P1, hành vi đã đo | **Mesh hạt có thể mất cả cụm vì cấp quota theo thứ tự gần trước** (ClientVfxManager.java:976–1017, VfxFrameBudget.java:60–72). `dropped_quads=0` không chứng minh mọi mesh được nhận. | Chỉ đưa bộ chia từ `516eb80` lên nền mới bằng nhánh độc lập. Kiểm trường hợp mesh thường và hạt dùng chung 512 draw + trần vertex, rate 100%/60%, camera và fallback. ABBA trước đó ở 60% cho đủ 6 cụm trong 443/443 khung; không chứng minh tăng FPS hay giảm tick. Không nhập rate/đo đạc/xoay mesh thí nghiệm. |
| P2, phân tích tĩnh | **Reload cũ có đường ghi đè catalog mới.** VdfAssetCatalog.java:68–85 không kiểm thứ tự yêu cầu khi publish, trong khi cờ ở VdfWorkbenchScreen.java:479–515 chỉ giữ một màn. | Dùng mã phiên chung trước khi publish hoặc giải phóng tài nguyên; test hai lượt load hoàn tất theo thứ tự B rồi A, đóng/mở Workbench và resource reload. |
| P2, phân tích tĩnh | **GPU buffer khi resize có thể dở dang sau lỗi cấp phát** ở DistortionPipeline.java:406–438 và SoftVolumePipeline.java:301–334. | Tạo cặp buffer tạm, đổi nguyên bộ sau thành công; test lỗi tại bước tạo index rồi retry và kiểm không dùng buffer đã đóng. Chưa ép lỗi thiết bị thật. |
| P3, cần kiểm client | **Alpha texture chưa được xác nhận.** Tint đặc có thể khiến mesh texture bán trong suốt đi đường ghi depth/sort theo material (GpuMeshCache.java:219–253,514–520). | So sánh hai lớp trong suốt đảo gần/xa ở AUTO/vanilla/Iris, camera cắt vật cản, full/half-res. Không loại VFX chỉ vì cùng phủ vùng màn hình. |

## Giữ nguyên gì, tối ưu gì sau

- Giữ mô phỏng 120 Hz, dùng snapshot và nội suy hiện có; không giảm độ chính xác toàn cục. Arc-length Bézier đã có giới hạn bake và tìm nhị phân, curve đã có tra cứu có đường chính xác, snapshot có điều kiện trước khi xoay bộ đệm. Không có bằng chứng cần viết lại.
- Bài `phase_cycle` tải nặng trước đó tách hai vấn đề. Tick update phần hạt đã được đo 4,719 ms và export 1,375 ms ở cảnh 6 VFX; quota GPU tác động số mesh vẽ, không giảm mô phỏng trên Core. Đo lại matching A/B trên commit ứng viên trước khi công bố mức FPS. Không tăng trần 512 hay giảm rate mặc định.
- Với gameplay: nếu có số đo tải, thử bỏ quét tuyến tính theo ID sau khi đã chọn top-k trong StageDetectorRunner.java:79–85,147–152,299–307,553–560; giữ thứ tự, bộ lọc và các tie. Chưa có số đo TPS. Với Ribbon, chỉ thử index slot/lần thăm sau khi profile nhiều dải cùng lúc.
- **Thứ tự đề xuất:** (1) vòng đời beam, RING→ORBIT, DOT/ICD với GameTest; (2) thứ tự replay và lịch sử watcher với test live/seek/muộn; (3) namespace VDF, frustum/terrain và PackLint; (4) các ca GPU/reload cần client thật. Bộ chia mesh là nhánh hình ảnh riêng, có thể kiểm song song. Không gom tất cả vào một patch.

## Handoff chuyển stage và kiểm client từ xa

- **P1 · STATIONARY → ORBIT: vùng tác động đi theo quỹ đạo nhưng VFX cũ có thể nằm ở tâm.** StageInitializer.java:461–473 tạo neo tĩnh; StageRunner.java:613–637 gửi tín hiệu rồi init với initialCast=false. StageInitializer.java:405–432 chỉ gửi startOrbit khi initialCast; ClientVfxManager.java:591 chỉ cấu hình orbit khi nhận Start. Probe headless ghép OrbitMotionMath với SkillSession thật: FIXED_POINT bán kính 3, signal t=0,25 s, marker local origin lệch vị trí server 3 block ở 0,25/0,50/0,75 s. Áp dụng với asset trông đợi Runtime chuyển động, không phải mọi asset. Giải pháp là handoff motion và mốc giờ cho ID cũ, hoặc restart có chủ đích khi đổi mode. GameTest + hai client kiểm vị trí khi chuyển pha, vào muộn và clone; ARC/GRAVITY chỉ là đường cần rà tiếp, chưa xác nhận.
- **Kiểm pack từ xa:** SkillVdfContractAudit.java:23–28 dùng SkillCatalog cục bộ, trong khi dedicated server chỉ gửi SkillOption cho HUD; nó không thay cho lint trên bộ data pack + resource pack thực tế. Nếu cần kiểm khi kết nối, thiết kế manifest ID/schema gọn, không đồng bộ cả luật skill sang client.

## Kiểm chứng trên mốc gốc

- CI đúng SHA: [Build và NeoForge GameTest đều đạt](https://github.com/GodOfSwx/Runrender-26.1.2/actions/runs/49403619669).
- Đối chứng trực tiếp bằng JDK 25 ở checkout tách riêng: Core 204 JUnit + 15 ca phân bổ bộ nhớ (`-Xint`), Engine 136 JUnit, PackLint 24 JUnit, Python 14 test. PackLint integration fixture: 8 resource, 0 lỗi, 0 cảnh báo. Lượt Gradle trên workspace không lấy được wrapper do proxy/TLS; kết quả Gradle và GameTest ở trên đến từ CI.
- Không có lượt Minecraft client/GPU/Iris hay phép đo FPS/TPS mới trong audit. Chỉ dẫn mức chứng cứ ở từng mục; các probe ngoài checkout không được nhập vào main. Phạm vi gồm code production, test/fixture và những đường gọi liên quan; không phải chứng nhận mọi tổ hợp skill/pack.
