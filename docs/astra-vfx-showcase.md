# Ba mẫu VFX trên RunRender 26.1.2

Các hiệu ứng nằm trong mod và dùng được trên `main` mà không cần tính năng từ nhánh `astra`. Xem trước bằng Workbench (**F8**) hoặc lệnh dưới đây. Nếu đang phát mẫu khác, dùng `/vdf stop` trước khi thử tín hiệu.

| Mẫu | Xem trước | Pha hoặc biến thể để kiểm tra |
| --- | --- | --- |
| **Hổ Phách Hồi Âm** | `/vdf play runrender:astra_prism_ricochet` | Lõi hổ phách xoay khi tụ lực, để lại vệt ống xanh khi bay, bung hai vòng khi kết thúc. Dùng `/vdf phase runrender:astra_prism_ricochet bloom` để xem riêng pha bung. Có thể chỉnh `power` trong Workbench. |
| **Compass Aegis** | `/vdf play runrender:astra_aegis_guard` | Các phiến khiên 3D mở quanh người. `/vdf play runrender:astra_aegis_counter` xem riêng nhịp phản kích khi chặn đòn. |
| **Nhật Quỹ Thủy Triều** | `/vdf play runrender:sundial_tide` | Các mốc đồng mở quanh kim 3D. `/vdf signal recast` chuyển sang pha khép; `/vdf play runrender:sundial_tide_pulse` xem riêng nhịp xung. |

Xem trước bằng `/vdf` không chạy gameplay server: không có va chạm đạn, đòn bị chặn hay nhịp sát thương thật. Dùng pack mẫu bên dưới để thử các sự kiện đó.

## Bật ba skill mẫu trong world thử nghiệm

1. Dùng bản mod được build từ `main` có các VFX trên. Chép **cả thư mục** [`astra-showcase`](examples/astra-showcase) vào `datapacks` của world (cấp ngay dưới thư mục pack có `pack.mcmeta` và `data/`).
2. Chạy `/reload`. Nếu pack chưa bật, dùng `/datapack enable "file/astra-showcase"`. Có thể dùng `/skill validate` để kiểm tra dữ liệu nếu có quyền quản trị.
3. Chọn một skill dưới đây bằng `/skill select <ID>`. Phím cast mặc định là **K**:
   - `runrender:astra_prism_ricochet`: giữ rồi thả **K** để phóng. Thử bắn qua nhiều mục tiêu hợp lệ hoặc vào tường để thấy đạn dội một lần. Mỗi mục tiêu chỉ nhận một lần trúng trực tiếp từ cùng viên đạn.
   - `runrender:astra_aegis`: bấm **K** trước khi bị đánh. Phản kích chỉ hiện nếu khiên thực sự chặn đòn; mẫu không có khiên thụ động.
   - `runrender:sundial_tide`: đặt vùng trên mặt đất, chờ một nhịp xung rồi bấm **K** lần nữa để khép vùng.

Pack là tùy chọn. Nếu không bật, danh sách kỹ năng và cân bằng mặc định không đổi; cả năm VFX vẫn xem trước được.
