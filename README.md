# RunRender cho Minecraft 26.1.2

Mẫu phát triển Minecraft Java 26.1.2 với NeoForge 26.1.2.130, ModDevGradle 2.0.149,
Gradle Wrapper 9.2.1 và Java 25.

Trong IntelliJ, mở thư mục chứa `settings.gradle` và `gradlew.bat` như dự án
Gradle. Dùng Gradle Wrapper. Nếu IntelliJ hỏi SDK hoặc Gradle JVM, chọn JDK 25.

```powershell
.\gradlew.bat :runClient
.\gradlew.bat :build :core:check
.\gradlew.bat :engine:check
```

World, log và cài đặt client nằm trong `run/client`. JAR mod nằm trong `build/libs`.

- `src/core` (module `:core`) mô phỏng VDF và phát hiệu ứng trên JVM.
- `src/engine` (module `:engine`) chứa cấu hình và luật gameplay của skill.
- `src/runtime` tích hợp skill, VFX và Workbench vào Minecraft qua NeoForge.

Trong world, nhấn `F8` để mở Workbench hoặc dùng `/vdf play runrender:shape_3d`
để xem trước một hiệu ứng. Nhấn `F3+T` để nạp lại VDF sau khi sửa tài nguyên.

Với skill `CHARGED_PROJECTILE`, đặt `"pierce_entities": true` trong `projectile` để đạn xuyên
và gây sát thương trực tiếp một lần cho mỗi mục tiêu. Thêm `"rehit_on_reentry": true` để cùng viên đạn
có thể gây sát thương lần nữa sau khi ra hẳn rồi đi vào lại vùng va chạm của mục tiêu. Chạm mép hoặc
đổi hướng khi còn ở bên trong vẫn tính là một lần. Tùy chọn này điều khiển sát thương trên quỹ đạo của skill.

Đặt `"max_bounces": 1` trong cùng mục `projectile` để đạn bật khỏi mặt block một lần.
Giá trị từ 0 đến 16, mặc định là 0. Tốc độ được giữ sau cú dội và mọi chặng đều tính vào
`max_range`. Kết hợp với hai tùy chọn xuyên ở trên để đạn có thể trúng lại mục tiêu trên đường về.
Để mesh bám đúng đường đạn, khai báo đường bay VDF theo trục `+Z` của `LOCAL`, với tốc độ khớp skill.

Với hạt VFX chuyển động bằng vận tốc, đặt `"blockFaces": true` trong `emit.motion.bounce` để dò mặt
tường, sàn và trần theo đường đi của tâm hạt. `restitution` điều chỉnh tốc độ bật ra theo pháp tuyến,
còn `friction` là tỷ lệ vận tốc giữ lại dọc theo mặt tiếp xúc.

### Miễn sát thương theo điều kiện

Thêm mục `damage_immunity` ở cấp gốc của JSON skill trong datapack. Có thể dùng riêng từng điều kiện hoặc kết hợp cả hai.

```json
{
  "damage_immunity": {
    "on_cast": {
      "duration_ticks": 6,
      "damage_tag": "runrender:is_melee"
    },
    "on_incoming_hit": {
      "health_below": 0.30,
      "cooldown_ticks": 100
    }
  }
}
```

- `on_cast` bắt đầu khi dùng chiêu thành công. Ví dụ trên cho người tung chiêu 6 tick (0,3 giây) miễn đòn cận chiến. Gắn vào skill có `mobility.kind` bằng `DASH` để tạo động tác né. Sát thương rơi vẫn đi qua lớp bảo vệ này.
- `on_incoming_hit` hoạt động khi người chơi đang chọn skill. Khi máu **trước đòn** dưới 30%, khiên chặn sát thương sắp trừ vào tim hấp thụ hoặc máu và hồi riêng trong 100 tick (5 giây). Ở đúng 30% máu, đòn đánh vẫn đi qua. Một đòn bị né hoặc đã giảm về 0 không tiêu lượt khiên.
- Cả hai điều kiện đều nhận `damage_tag` tùy chọn, ví dụ `minecraft:is_fire`. Bỏ trường này để áp dụng cho mọi loại sát thương có thể miễn. Tag `minecraft:bypasses_invulnerability` (gồm hư không và lệnh kill trong cấu hình vanilla) luôn đi qua. Lực đẩy được xử lý riêng với lượng sát thương.
- Đổi chiêu vẫn giữ thời gian né đã kích hoạt và hồi riêng của từng khiên. Hồi sinh, thoát game, đổi chiều không gian hoặc chạy `/reload` kết thúc thời gian né đang mở. Hồi khiên tiếp tục tính theo tick server. Lệnh `/skill cooldown reset` có thể làm mới khiên của người chơi.

**Hộ Thuẫn Phản Kích** có sẵn trong bản mod. Dùng `/skill select runrender:aegis_ward` để chọn. Khi thi triển, chiêu tốn 18 năng lượng và cho phép chặn một đòn trong 40 tick. Đòn được chặn tốn thêm 8 năng lượng và đẩy lùi mục tiêu hợp lệ ở gần.

Khi máu dưới 35%, nội tại của Hộ Thuẫn có thể chặn cả khi người chơi đang chọn chiêu khác (`always_active`). Khiên của chiêu đang chọn được xét trước. Hộ Thuẫn tốn 1,5 năng lượng cho mỗi điểm sát thương chặn được, tiếp tục bảo vệ trong 20 tick và hồi nội tại trong 120 tick. Nếu không đủ năng lượng, lần thử không tiêu lượt chặn hay bắt đầu hồi khiên.

Chạy bài kiểm thử sát thương trên server NeoForge bằng `.\gradlew.bat -I src/integrationTest/immunity.gradle :runGameTestServer --offline`.

[MDK gốc cho Minecraft 26.1.2](https://github.com/NeoForgeMDKs/MDK-26.1.2-ModDevGradle)

### Kiểm tra datapack và VDF mà không mở Minecraft

Từ thư mục dự án (JDK 25), chạy `.\gradlew.bat :packlint:lintRunRenderPack "-PpackDir=D:\packs\my-pack"`
hoặc `./gradlew :packlint:lintRunRenderPack -PpackDir=/path/to/pack`. Nếu bỏ `packDir`, lệnh kiểm tra tài nguyên
có sẵn của mod. Thư mục đã giải nén phải chứa `data/<namespace>/skills/` và/hoặc `assets/<namespace>/vdf/`;
đặt cả tài nguyên phụ thuộc trong cùng gốc. Công cụ không mô phỏng ưu tiên giữa nhiều pack.

Linter dùng bộ biên dịch skill của engine (gồm `extends`, biến, reaction và passive), bộ đọc VDF của core và cùng
quy tắc đối chiếu skill–VDF với client (asset, tham số, tín hiệu). Kết quả gồm đường dẫn tệp và trường JSON.
Lỗi trả mã thoát khác 0; cảnh báo không làm hỏng build. Không cần khởi chạy client hoặc server. Chạy bộ kiểm thử
bằng `.\gradlew.bat :packlint:test`.

Thử bốn cơ chế stage và phân thân bằng [datapack mẫu tùy chọn](docs/stage-expansion.md).
Kiểm tra pack mẫu trước khi mở game bằng `.\gradlew.bat :packlint:lintStageExpansionExamples`.

Để xem lý do chọn nhánh, mục tiêu và tín hiệu VFX của **một lần cast thật** trên server, xem [lệnh skill trace](docs/skill-trace.md).
