# So sánh cách đặt hạt khi phát liên tục

Resource pack tùy chọn, cần build RunRender có hỗ trợ `emit.ratePlacement`.
Không cần shader riêng hoặc datapack.

1. Chép thư mục `packs/particle-birth-spacing` vào `resourcepacks` và bật pack.
2. Nhìn ngang vào khoảng trống, chạy `/vdf play doma_core_trials:birth_spacing`.
3. Hoặc mở Workbench bằng `/vdf ui`, tìm `birth_spacing`, phát và kéo đến khoảng **0,30–0,37 giây**.

- **Hàng trên:** mặc định, hạt sinh cùng bước đặt chung tại điểm cuối.
- **Hàng dưới:** `BIRTH_TIME`, hạt được đặt theo mốc sinh trên đường đi.

Hai hàng chung tốc độ 24 block/s, rate 240 hạt/s, kích thước, màu và lifetime.
Đây là mẫu so sánh mật độ vị trí, không phải bài đo FPS.
