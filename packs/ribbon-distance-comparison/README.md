# So sánh cách lấy mẫu ribbon

Resource pack tùy chọn cho build RunRender có `ribbon.sampling: "DISTANCE"`.

Chép `packs/ribbon-distance-comparison` vào `resourcepacks`, bật pack,
nhìn ngang vào khoảng trống và chạy `/vdf play doma_core_trials:ribbon_distance`.
Hoặc mở `/vdf ui`, chọn `ribbon_distance` và kéo timeline tới khoảng **0,45 giây**.

- **Vệt trên:** ngưỡng khoảng cách kiểu cũ.
- **Vệt dưới:** đặt điểm cách đều theo quãng đường, với `spacing: 0.14` block.

Hai vệt dùng cùng chuyển động tăng tốc, tuổi điểm, bề rộng, màu và trần 48 điểm.
Cách mới có thể tạo nhiều điểm hơn trong cùng thời gian nhưng không đổi trần.
Đây là mẫu kiểm vị trí lấy mẫu, không phải benchmark FPS.
