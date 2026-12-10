# Nhân bản stage giữa đường bay

Đặt `clone_self` trên một stage có motion `STRAIGHT`, `GRAVITY`, `ARC` hoặc
`TERRAIN_FOLLOW`. Bỏ trường này thì gameplay cũ không đổi.

```json
"clone_self": {
  "every_distance": 5.0,
  "every_ticks": 12,
  "max_clones": 2,
  "split_vfx_asset": "runrender:sundial_tide_pulse"
}
```

- Cần ít nhất một ngưỡng: `every_distance` (0.125–1024 block **đã đi**, không phải khoảng cách tới caster)
  hoặc `every_ticks` (1–1200 tick tính từ lúc vào stage). Đạt một trong hai là đủ. Nhiều ngưỡng trong một tick
  cũng chỉ tạo một bản sao, sau khi di chuyển và giải quyết tương tác; không tách khi vừa vào hoặc rời stage.
- `max_clones` mặc định 1, tối đa 8. Loại bỏ cơ hội bị chặn, không xếp hàng. Mỗi lần tạo đều kiểm tra
  chủ hiện tại, giới hạn số stage của caster/server và độ sâu. Server nhận tối đa 32 bản sao/tick.
  Các stage tiếp theo trên cùng vật thể không đặt lại số bản sao đã sinh. Nhánh bản sao và
  hậu duệ của nó không được tự nhân bản.
- Đây **không** phải `SPAWN_STAGE`: không chạy lại cast, on-enter hay tính lại vận tốc từ cấu hình. Bản sao giữ
  vị trí/hướng và vận tốc hiện tại, quãng đường/đời còn lại, nhịp xung, charge, các hệ số khuếch đại hiện tại
  và trạng thái xuyên mục tiêu trước thời điểm tách. Từ tick kế tiếp nó quét va chạm độc lập; hai nhánh
  cùng cast ID nên vẫn tuân theo cooldown hiệu ứng theo cast. Bản sao không lấy cửa sổ recast của bản gốc.
- Hai vật thể ban đầu **trùng vị trí, trùng hướng**; không có góc xòe ngầm. VFX theo stage dùng instance ID
  riêng, tiếp tục đồng hồ/tín hiệu của bản gốc, có thể dừng độc lập. `split_vfx_asset` là VDF tùy chọn
  phát **một lần ở điểm tách** (tối đa 2 giây), giúp nhận biết lúc sinh bản sao mà không đổi quỹ đạo.
