# Demo Địa Chấn (PAL)

- Dùng cùng JAR RunRender của nhánh thử nghiệm ở cả máy chủ lẫn máy khách, cùng Minecraft 26.1.2 và NeoForge. Cài [PAL 1.2.10+26.1](https://modrinth.com/mod/player-animation-library/version/edC6tpuF) trên mỗi máy khách muốn xem động tác. PAL không được đóng gói trong RunRender; máy chủ riêng không cần cài PAL.
- Đặt thư mục `pal-ground-slam` này vào `datapacks` của thế giới rồi chạy `/reload` (hoặc bật pack khi tạo thế giới). Đây là skill thử nghiệm, không bật sẵn.
- Đổi sang góc nhìn thứ ba (F5), đứng trên mặt đất và dùng `/skill cast runrender:demo_ground_slam` với quyền lệnh, hoặc chọn bằng `/skill select runrender:demo_ground_slam` rồi dùng phím cast.
- Khi thử hai máy, để người thứ hai đứng gần và nhìn nhân vật đang cast. Đặt mob thù địch trong phạm vi 3,5 block; thử thêm một lượt bị đánh trong lúc đang quỳ để kiểm tra hủy động tác và không gây sát thương.

Server duyệt lượt cast rồi gửi tín hiệu quỳ/tích lực. Sau 14 tick, cú đấm dùng đường sát thương có sẵn của RunRender; PAL nhận tín hiệu chạm đất từ lần thực thi thành công và phát đoạn đứng dậy. Nếu cast bị hủy, server không gửi clip chạm đất. Có thể thấy chênh lệch hình ảnh nhỏ do mạng và nhịp render; PAL không gọi ngược vào gameplay. Demo chưa chỉnh góc nhìn thứ nhất, không thay hitbox và tái dùng VFX có sẵn.

Hai clip PAL nằm trong `assets/runrender/player_animations/ground_slam.json`. Giữ mốc gần chạm đất ở cuối clip windup và đặt điểm chạm đất tại đầu clip impact. Giữ hai clip không lặp để pose tự hết ngay cả khi không nhận được tín hiệu kết thúc.
