# So sánh góc xoay ở mối nối vòng Bézier

Resource pack tùy chọn cho build RunRender có `orientationMode: "TRANSPORT_CLOSED"`.

1. Chép `packs/bezier-roll-comparison` vào `resourcepacks` và bật pack.
2. Nhìn ngang vào khoảng trống, chạy `/vdf phase doma_core_trials:bezier_roll orbit`.
3. Quan sát lúc hai hình chóp trở về điểm xuất phát, khoảng mỗi 3 giây.
   Để xem từng đầu mối nối, mở `/vdf ui`, chọn `bezier_roll`, chọn **Toàn bộ**
   rồi kéo qua hai đầu timeline.

**Chóp cam ở trên:** `TRANSPORT` làm đối chứng.
**Chóp xanh ở dưới:** `TRANSPORT_CLOSED`, bù góc xoay quanh vòng.

Hai chóp dùng cùng một đường cong ở hai độ cao và cùng nhịp chuyển động.
Đây là mẫu kiểm hướng mesh, không phải bài đo FPS.
