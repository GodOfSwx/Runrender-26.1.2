# Bản sao động, nhánh stage và phân thân

Bật datapack [stage-expansion](examples/stage-expansion) trong một world thử nghiệm:
chép **cả thư mục** vào `datapacks` của world, chạy `/reload`, rồi chạy
`/skill validate` nếu có quyền quản trị. Chọn skill bằng `/skill select <ID>`.
Phím cast mặc định là **K**. Không bật pack thì danh sách skill mặc định không đổi.

| Skill mẫu | Cách thử |
| --- | --- |
| `runrender:demo_dynamic_fan` | So sánh lần giữ **K** ngắn và lần tụ đầy; sau đó thử đứng gần vài mob thù địch. Số tia tăng theo tụ lực, stack trạng thái trên người cast và số mục tiêu hợp lệ quanh điểm sinh. |
| `runrender:demo_conditional_impact` | Bắn trúng mob với hai mức tụ lực để thử hai nhánh. Bắn vào tường lúc cúi và lúc đứng. Bắn vào khoảng trống để thử nhánh hết tầm (chỉ kích hoạt nếu tụ đủ). Hai nhánh dùng xung VFX khác nhau. |
| `runrender:demo_stage_split` | Bắn ra khoảng trống dài hơn 5 block. Vòng lóe hổ phách đánh dấu lúc stage sinh bản sao. Hai viên ban đầu có cùng vị trí và hướng nên có thể trùng hình khi đi thẳng; đây không phải kiểu tỏa quạt. |
| `runrender:demo_echo_strike` | Bấm **K**, rồi đánh cận chiến một mob hợp lệ trong tầm của phân thân. Phân thân đứng tại chỗ và đánh bồi; không dùng lại toàn bộ skill đã cast. |
| `runrender:demo_echo_guard` | Bấm **K** khi đang mất máu rồi đứng gần phân thân để nhận nhịp hồi máu. Đi khỏi tầm để so sánh. |

`/vdf play` chỉ xem hiệu ứng; nó không chạy các luật gameplay trên.

## Dùng trong skill JSON

- **`stage.spawn_pattern.count`** là số nguyên `1..32` hoặc biểu thức.
  Ví dụ: `"count": "1 + floor(charge_ratio * 3) + min(caster.stacks('runrender:focus'), nearby_targets)"`.
  `nearby_targets` đếm mục tiêu hợp lệ quanh điểm sinh; `nearby_radius` mặc định
  8 block, tối đa 16. Server dừng đếm khi đã tìm đủ 32 mục tiêu hợp lệ.
  Kết quả được làm tròn rồi giới hạn trong `1..32`.
  `SINGLE` vẫn chỉ sinh một bản; các giới hạn stage vẫn được áp dụng.
- **`stage.transitions`**: `on_entity_hit`, `on_block_hit` và `on_expire`
  nhận đích dạng cũ, một object có `when`, hoặc mảng nhánh.
  Xét từ đầu đến cuối và chọn nhánh đầu tiên khớp. Chỉ nhánh cuối được bỏ
  `when` để làm mặc định. Không khớp nhánh nào thì không chuyển theo sự kiện đó.
  `target` là đối tượng bị đạn chạm, chỉ có ở `on_entity_hit`;
  `on_kill` tiếp tục có ưu tiên như trước.
  ```json
  "on_entity_hit": [
    { "when": { "left": "charge_ratio", "op": ">=", "right": 0.65 }, "to": "heavy" },
    { "to": "light" }
  ]
  ```
- **`stage.clone_self`** áp dụng cho `STRAIGHT`, `GRAVITY`, `ARC` và
  `TERRAIN_FOLLOW`. Ví dụ: `"clone_self": {"every_distance": 5, "max_clones": 1}`.
  Có thể dùng `every_ticks` thay thế hoặc kết hợp; hai mốc trùng một tick chỉ tách
  một lần. Bản sao giữ trạng thái chuyển động, thời gian/tầm còn lại và hệ số
  hiện tại. Bản sao không tự tách tiếp và không bỏ qua giới hạn số stage.
  Thêm `split_vfx_asset` nếu muốn phát hiệu ứng tại điểm tách.
- **`caster_echo`** áp dụng ở cấp skill. `REPEAT_STRIKE` đánh bồi có kiểm tra
  mục tiêu; `SUPPORT_HEAL` hồi máu cho chủ trong tầm, cần `target_filter.mode` là
  `SELF_ONLY` hoặc `ALLY_AND_SELF`. Dùng `duration_ticks`,
  `interval_ticks`, `max_actions`, `amount` và `range` để đặt giới hạn.
  Phân thân không sao chép người chơi đang kết nối, đồ đạc hay quyền và
  không tự cast skill tùy ý. Mỗi người chỉ có một phân thân hoạt động;
  cast lại không kéo dài thời gian của phân thân đã có.

Tham khảo [JSON Schema](schemas/runrender-skill.schema.json). Để kiểm tra cả
skill mẫu lẫn liên kết VDF mà không mở Minecraft:

```powershell
.\gradlew.bat :packlint:lintStageExpansionExamples
```
