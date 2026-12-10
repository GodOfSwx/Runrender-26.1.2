# Số lượng phần tử động của spawn pattern

Giữ số nguyên `count: 1..32` như cũ, hoặc dùng chuỗi biểu thức (tối đa 128 ký tự):

```json
"spawn_pattern": {
  "mode": "RING",
  "radius": 2.5,
  "nearby_radius": 8,
  "count": "1 + floor(3 * charge_ratio) + min(caster.stacks('runrender:focus'), nearby_targets)"
}
```

- `radius` là bán kính đặt phần tử của vòng; `nearby_radius` là bán kính **đếm** mục tiêu tại điểm khởi tạo stage, mặc định 8 block, phạm vi `(0,16]`.
- `nearby_targets` chỉ dùng trong `spawn_pattern.count`. Server đếm đối tượng sống có hộp va chạm chạm vùng cầu, thỏa `target_filter` của skill và không thuộc diện loại trừ của stage. Để giữ tải ổn định, chỉ xét 64 ứng viên sống trong hộp giới hạn và dừng ở 32 mục tiêu hợp lệ. Trong đám đông rất dày đây là số đếm có giới hạn, không nhất thiết là tổng số sinh vật.
- Biểu thức được biên dịch lúc nạp pack. Server tính **một lần** khi tạo pattern từ cast, chuyển stage, hoặc spawn ngoài; không truy vấn xung quanh nếu không dùng `nearby_targets`. Các slot của `STAGGERED_SALVO` giữ nguyên số lượng đã tính kể cả khi charge, stack, số mục tiêu thay đổi sau đó.
- Kết quả làm tròn gần nhất rồi chặn trong `[1,32]`; `SINGLE` luôn là 1. Không dùng `count = 0` để hủy cast. Biểu thức vẫn phải tuân thủ giới hạn stage toàn server và theo caster; các slot động đã hẹn nhưng chưa phóng cũng chiếm chỗ.
