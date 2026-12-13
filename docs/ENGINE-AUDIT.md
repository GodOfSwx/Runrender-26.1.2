# RunRender :engine - Audit headless đợt 1

**Mốc đối chiếu:** `main` tại `e46d4a6`, đã chứa audit runtime trước đó. Phạm vi thay đổi: module JVM thuần `:engine` và test đi kèm. Các vấn đề ở HUD, mạng, render hoặc lifecycle server không đổi chỉ để xử lý một lỗi Engine.

## Cách rà

- Rà hai hướng độc lập rồi phản biện chéo. Hướng luật gameplay bám các điểm gọi vào Engine về năng lượng, lượt/cooldown, recast, charge/sustain/combo, trạng thái, trigger và miễn sát thương. Hướng toán và lựa chọn mục tiêu kiểm quỹ đạo, bước quét, hướng lái và ranh giới cone. Với những thay đổi bên dưới, test tái hiện chạy trên mã gốc trước khi chạy trên bản sửa.
- Chạy `:engine:check` với JDK 25, biên dịch nghiêm ngặt, kiểm ranh giới module và ngưỡng JaCoCo. `:packlint:check` giữ đối chứng với các asset hiện có. Các phép thử toán trong JVM không thay cho ca chơi NeoForge/client thật.

## Các lỗi đã sửa

| Nhóm | Thay đổi |
| --- | --- |
| DOT | Tick có potency bằng 0 vẫn đi qua đúng nhịp. Khi làm mới thành potency dương, các nhịp im lặng trước đó không được tính bù hoặc gán cho người vừa làm mới. Nhịp đúng tick làm mới vẫn theo thứ tự gọi hiện tại. |
| Cooldown | Thêm hình phạt cooldown không còn kéo ngắn một deadline đang vượt trần hình phạt do haste âm. Giữ trần hiện có khi timer chưa vượt trần. |
| Quỹ đạo ARC | Tính độ dài bước quét theo đoạn cong trong tick thay vì chỉ dây cung hai đầu. Mẫu có đỉnh nằm giữa được xét cả hai phía; hai đầu có thể gần nhau dù đoạn cong đi lên cao. Giữ mô hình quỹ đạo và điểm cuối, không đổi tốc độ khai báo. |
| Lái homing | Gần hướng đối diện, giữ mặt phẳng quay về phía mục tiêu để bước quay không làm góc lệch tăng. Khi hai hướng thực sự đối nhau, chọn trục dự phòng tất định. |
| Chọn mục tiêu theo cone | Chỉ bỏ giới hạn cone ở ngưỡng `minCos <= -1` như hợp đồng của bộ chọn. Cone 179,5° vẫn lọc mục tiêu nằm thẳng phía sau. Không thay quy tắc chuyển góc từ phía runtime. |

## Chưa đổi trong đợt này

- **Cần chốt thứ tự hoặc hợp đồng gameplay:** tính regen cũ/mới ở đúng thời điểm reload, phạt cooldown với kỹ năng có cooldown gốc bằng 0, cửa sổ recast đúng một tick. Các ca này đã quan sát ở mức rule nhưng không đổi hành vi cuối cùng khi chưa đối chiếu vòng gọi server và ý đồ asset.
- **Cần đối chiếu schema với loader:** trường khai báo không áp dụng cho từng mode, cận dưới `hit_radius` của TERRAIN_FOLLOW và giới hạn mở rộng kế thừa/biến. Chưa nới hoặc siết tương thích pack ở đợt này.
- **Cần kiểm trên game:** một ARC ngắn/hẹp có đỉnh cao đi qua vật cản, mục tiêu homing gần hướng ngược lại, DOT làm mới giữa hai người đánh và cooldown có haste âm. Cần kiểm riêng hợp đồng GRAVITY `max_bounces`; không suy từ cách STRAIGHT nảy block. Không có kết luận TPS/FPS.
