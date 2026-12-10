# Demo động tác nhân vật (PAL — Tùy chọn)

- PAL ([Player Animation Library 1.2.10+26.1](https://modrinth.com/mod/player-animation-library/version/edC6tpuF)) là **dependency tùy chọn ở phía client** (`optional`, không đóng gói trong JAR RunRender; dedicated server không cần cài PAL và client không cài PAL vẫn chạy RunRender bình thường).
- Mọi skill trong datapack đều có thể gắn animation riêng qua mục `"animation"` trong JSON skill:
  ```json
  "animation": {
    "windup": "runrender:ground_slam_windup",
    "active": "runrender:ground_slam_impact",
    "cancel_on_interrupt": true
  }
  ```
- Đặt thư mục `pal-ground-slam` này vào `datapacks` của thế giới rồi chạy `/reload` (hoặc bật pack khi tạo thế giới).
- Đổi sang góc nhìn thứ ba (`F5`), đứng trên mặt đất và dùng `/skill cast runrender:demo_ground_slam`, hoặc chọn bằng `/skill select runrender:demo_ground_slam` rồi bấm phím cast.
- Server duyệt lượt cast rồi gửi tín hiệu `windup` (`PLAY`). Sau 14 tick, cú đấm thực thi sát thương theo luật server của RunRender và gửi tín hiệu `active` (`PLAY`). Nếu cast bị hủy khi đang windup và `cancel_on_interrupt` là `true`, server gửi tín hiệu `STOP`. PAL hoàn toàn chỉ trình diễn ở client và không gọi ngược vào gameplay.
- Hai clip PAL mẫu nằm tại `assets/runrender/player_animations/ground_slam.json` (dạng one-shot `loop: false` để pose tự kết thúc sạch).

Kiểm tra cú đấm từ góc nhìn nghiêng ở góc thứ ba: tay phải vung ra phía trước,
dừng ngay trên đất hết windup, hạ thêm khi vào active, giữ điểm chạm một tick
rồi rút tay trước khi đứng dậy. Đây là pose dành cho mặt phẳng; nó không tự
chỉnh tay theo bậc thang, địa hình nghiêng hay vị trí mob.


## Ba động tác bổ sung

Bật lại cùng datapack này (không cần pack thử khác). Tất cả là skill demo riêng,
không thay ID hay dữ liệu của các skill khác. Dùng góc nhìn thứ ba để kiểm tra.

| Lệnh | Động tác |
| --- | --- |
| `/skill cast runrender:demo_pal_guard` | Thủ Thế: giơ cẳng tay trái chắn rồi hạ xuống. Server mở khiên ngay lúc cast; pose giơ tay ngắn, không cố giữ theo số hit. |
| `/skill cast runrender:demo_pal_javelin` | Ném Lao: rút tay phải ra sau, vung ném và thả theo quán tính. Cast một lần, không giữ phím; server phóng ở Active sau 8 tick. |
| `/skill cast runrender:demo_pal_palm_burst` | Song Chưởng: thu tay về ngực rồi đẩy cả hai tay ra trước. Server đẩy mục tiêu hình nón sau 7 tick windup. |

Clip của ba skill này nằm trong `assets/runrender/player_animations/combat_gestures.json`.
Nếu bị ngắt trong windup của Ném Lao hoặc Song Chưởng, server hủy trước khi
phóng lao/đẩy mục tiêu và không phát clip active. Các clip không thay hitbox,
không phát chuyển động ở góc nhìn thứ nhất và không tự đảo theo tay thuận.
