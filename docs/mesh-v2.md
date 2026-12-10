# Mesh v2: mọc từ mặt đất và xói mòn

Mốc này chỉ thay đổi VFX phần tử `mesh` (OBJ và hình khối procedural `shape`); không đổi projectile, điều kiện cast hoặc mesh của particle. Nếu không có `dissolveOverLife` hoặc đặt bằng 0, mesh cũ giữ nguyên cách render.

| Trường | Giá trị |
|---|---|
| `dissolveOverLife` | Số hoặc chuỗi `[[t, progress], ...]` trong [0, 1]. `t` là phần tuổi của phần tử; 0 = hiện đủ, 1 = ẩn hẳn. Giảm từ 1 → 0 để mọc từ chân lên, tăng 0 → 1 để xói từ đỉnh xuống. Mặc định 0. |
| `dissolveEdgeWidth` | Bề rộng viền theo chiều cao local [0, 0.35], mặc định 0.08. Đặt 0 để tắt viền sáng nhưng giữ đường cắt nhiễu. |
| `dissolveEdgeColor` | RGB [0, 1] của viền không phụ thuộc ánh sáng bề mặt, mặc định `[1, 0.62, 0.24]`. Shader Minecraft vẫn áp sương mù; không bảo đảm bloom. |
| `dissolveScale` | Tần số noise 3D trong tọa độ OBJ [0.05, 64], mặc định 3. |

Đường GPU giữ VBO tĩnh và chỉ tính noise gần mép cắt. Đổi lại, không dùng đường shader mesh GPU khi bật Iris/shader pack ở chế độ `auto`. Đường vanilla cho mesh đã bật dissolve dùng trong suốt thay cho additive, không có đường cắt theo pixel hay viền sáng: thu nhỏ theo trục Y local quanh đáy hình đã bake, đồng thời giảm alpha. Hình phẳng không có chiều cao thì chỉ fade. Tất cả instance của cùng hình vẫn dùng chung mesh tĩnh; màu và tiến độ nằm trong uniforms riêng của lượt vẽ.

Đáy là `minY` của mặt OBJ đã bake, không phải tọa độ 0 của file. Muốn mọc thẳng từ mặt đất, giữ +Y local hướng lên, dùng `ground` và bù `ground.offsetY = -minY * scaleY` (có thể cộng một khoảng hở nhỏ). Nếu xoay hay dùng scale Y âm thì hướng chạy theo +Y local, không tự đổi theo trục Y thế giới.

## Kiểm tra trong client

- `/vdf play runrender:mesh_test/crystal_rise`
- `/vdf play runrender:mesh_test/crystal_erosion`

Hai mẫu dùng cùng một OBJ lệch đáy +0.24. Dừng mỗi lượt bằng `/vdf stop`. So cùng góc nhìn ở `/vdf shaders gpu` và `/vdf shaders vanilla` khi không bật shader pack; kiểm tra toàn bộ mesh xuất hiện/biến mất và chân không trượt. Trả về `/vdf shaders auto` trước khi bật Iris và ghi tên/phiên bản shader pack. Đo hiệu năng ở 1920×1080 trên RTX 3050 Ti Laptop theo AGENTS.md; không suy ra FPS hay mức tương thích từ unit test.
