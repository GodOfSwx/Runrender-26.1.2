# RunRender | Một lượt kiểm thử client cho nhánh audit

Pack này chỉ chứa fixture, không thay đổi dữ liệu game mặc định. Dùng world **bản sao**. Copy thư mục `audit-client-motion` vào `resourcepacks` của hai client và `datapacks` của world thử. Bật resource pack, chạy `/reload` ở server, dùng cùng commit và bản mod cho server/client.

1. **Chuyển neo.** Đứng trên nền phẳng, nhìn ngang vào vùng trống rồi chạy `/skill cast doma_audit:motion_handoff`. Marker đứng yên trước mặt khoảng 4 s, quay bán kính 3 block trong khoảng 12 s, rồi dừng tại vị trí cuối khoảng 5 s. Vệt xanh khi quay không được biến mất đột ngột ở mốc dừng (cho phép nó mờ hết trong ~0,95 s). Người A quan sát từ đầu; người B đi vào vùng tracking giữa lúc quay, rồi thử vào lại sau mốc dừng. Hai người phải thấy marker cùng đường và không có bản sao. Quay một clip ngắn có hai mốc chuyển và ghi tick/giây lúc B vào nếu thấy lệch.
2. **Reload và resize GPU.** Trong world thử, bấm nạp lại ở Workbench, đóng/mở lại rồi bấm F3+T. Kiểm danh sách và preview giữ bản mới, không báo kết quả từ màn hình đã đóng. Vào lại world và kiểm texture của fixture. Chạy Rift ở AUTO, đổi kích thước cửa sổ hoặc bật/tắt fullscreen ở lúc volume/khúc xạ đang hiện; chạy lại sau một lần reload tài nguyên. Ghi log nếu hiệu ứng mất, frame đen hoặc game báo lỗi. Lượt này chỉ kiểm tra đường GPU bình thường; không cần cố tình làm GPU hết bộ nhớ.
3. **Texture alpha (chẩn đoán, chưa phải tiêu chí của bản sửa).** Chạy `/vdf play doma_audit:texture_alpha` trước phông có màu/hoa văn. So hai mặt trước/sau ở `/vdf shaders auto` (tắt shader pack) rồi `/vdf shaders vanilla`. Hai card mesh có tint đặc nhưng lấy alpha từ texture kính trắng; vùng giao nhau phải thấy cả hai lớp và đổi sắc chủ đạo khi đảo trước/sau. Chụp cùng góc cho hai chế độ; không ép GPU khi đang bật Iris. Trả chế độ về `/vdf shaders auto` khi xong.

Gửi một lần: commit, 1 clip chuyển neo (nếu được), ảnh vùng giao nhau hai chế độ, và log **chỉ khi có lỗi**. Chưa cần benchmark FPS cho các mục đúng/sai này. Trong cùng lượt có thể thêm bước bộ chia mesh dưới đây.


## 4. Bộ chia mesh (chỉ trên nhánh test client)

Dùng AUTO, shader pack tắt. Đứng yên và giữ nguyên hướng khi gọi lần lượt `/vdf play doma_audit:mesh_saturated` và `/vdf play doma_audit:mesh_plain_marker`. Cụm 600 mesh tĩnh nằm trước mặt. Lia nhẹ về phía marker vàng rồi trở lại, giữ cả cụm xanh trong tầm nhìn. Khi chỉ marker vàng vào/ra, các hạt xanh không được đổi đột ngột. Dùng `texture_alpha` như mesh thường đi kèm, hoặc chạy lại cảnh 6 `phase_cycle_rate60` đã có nếu cần kiểm cả sáu cụm. Không tăng cap hoặc giảm tốc độ phát hạt mặc định.

Bộ chia mới mặc định bật trên nhánh test. Chỉ cần so thêm với `runClient -PrunrenderFairParticleMesh=false` nếu thấy nháy/mất cụm; xem [chi tiết A/B](../../docs/VFX-PARTICLE-MESH-BUDGET-AB.md).

## Kiểm lại sau bản sửa alpha và F8

Trên `9921785`, phép thử với RTX 3050 Ti Laptop (1920×1080, tắt shader pack) đã xác nhận chuyển neo, hai client, vệt Ribbon, resize Rift và quota mesh. Phép thử alpha vẫn tái hiện lớp phía sau biến mất trên GPU; F8 lúc mở lần đầu có thể chọn nhầm hiệu ứng. Không cần chạy lại cả ma trận hiệu năng để xác nhận hai bản sửa này.

1. **Alpha GPU:** Chạy `/vdf shaders auto`, rồi `/vdf play doma_audit:texture_alpha`. Kiểm vùng giao khi mặt xanh nằm trước, rồi khi mặt đỏ nằm trước. Cả hai lớp phải đóng góp màu; sắc chủ đạo đổi theo lớp trước. So với `/vdf shaders vanilla` ở cùng góc, không đòi khớp từng pixel vì hai đường render có cách chiếu sáng khác. Thử lại sau F3+T để kiểm cache phân loại texture.
2. **F8:** Từ client mới mở, chạy `/vdf play doma_audit:texture_alpha` rồi mở F8 ngay. Highlight và timeline phải cùng trỏ `texture_alpha`, không tự phát lại. Đóng F8, chạy `/vdf play doma_audit:motion_handoff`, mở lại F8 để kiểm đổi preview sau lệnh mới. Chọn mục khác bằng tay khi Workbench đang mở; resize hoặc reload không được giành lại lựa chọn. Có thể đối chứng trường hợp không có preview bằng `/vdf stop`.

Thời gian bắt kịp của người vào muộn (0,30–0,90 s trong lượt trước) không thuộc hai bản sửa trên. Chưa xác nhận tương thích Iris và chưa có kết luận FPS.

Đường GPU giữ quy tắc cũ cho texture đặc, cutout (alpha chỉ 0/255), additive và texture động/texture do mod khác thay. Bản sửa phân loại PNG tĩnh của `SimpleTexture` giới hạn 1.048.576 pixel và 4 MiB dữ liệu nén; nếu không đọc được hoặc vượt giới hạn thì giữ cách chọn pass cũ. Kết quả được dùng lại tới lần reload tài nguyên. Không có thay đổi GLSL hoặc cap draw.
