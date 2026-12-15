# A14: chuyển động khi chuyển stage

**Protocol 13.** Cài cùng bản mod trên cả server và client. Gói `MOTION` bổ sung vào luồng điều khiển VFX; không trộn hai đầu 12/13. Không đổi schema VDF hoặc đưa mô phỏng hạt lên server.

- `STATIONARY` hoặc neo thế giới đang di chuyển → `ORBIT`: giữ ID và đồng hồ hiệu ứng. Sau khi Engine tính tâm, bán kính, pha và tiếp tuyến, Runtime gửi tham số kích thước, tín hiệu nếu có (tại vị trí thật của slot), rồi lệnh chuyển động. Các lệnh cùng đọc một tick của level trong lần chuyển stage đồng bộ; Core phát lại theo thứ tự ghi. Mốc bắt đầu quỹ đạo độc lập với tick cast. Slot quỹ đạo mới nhận tín hiệu vào pha không kèm điểm đích để giữ quỹ đạo riêng; slot sinh trễ mang theo UUID khóa gốc, không đổi điểm nhắm của stage trung gian.
- `ORBIT` → `STATIONARY`: tách neo tại điểm và hướng của stage mới kể cả khi không có tín hiệu. Mất mục tiêu với `HOLD_LAST_POSITION` chuyển tâm về thế giới nhưng giữ tuổi quỹ đạo. `LOCKED_TARGET` dùng UUID lúc cast, không tự chọn lại mục tiêu. Mất khóa với `EXPIRE` từ chối cả nhóm.
- Đổi đối tượng theo dõi: bên còn xem nhận điều khiển, bên rời nhận STOP cho riêng họ, bên mới nhận START và lịch sử. Fork đổi ID trong cả pose và lịch sử. Khi quá 64 sự kiện chỉ đảm bảo giữ thay đổi chuyển động gần nhất; replay cũ hơn là xấp xỉ.
- Tâm cố định có thể tái dựng theo thời gian. Với `WORLD_POSITION` hay tâm bám entity, lịch sử không lưu quỹ đạo từng tick của nguồn: người vào muộn dùng pose cuối hoặc vị trí entity đang biết; hạt và trail sinh trước đó **không đảm bảo giống từng điểm**. Lệnh thực sự đến muộn hoặc trùng chuyển pha tự động vẫn dùng cơ chế dựng lại có giới hạn 20 tick/lần cập nhật; lệnh đúng đồng hồ trong pha đang chạy có thể áp dụng ngay mà không quay lại từ đầu.

## Ca client cần xác nhận

Một người xem từ lúc cast, người kia xuất hiện khi đã vào quỹ đạo. So vị trí phần tử LOCAL ở mốc đổi, sau 5 và 10 tick, sau khi dừng, lúc đổi chunk và lúc quay lại. Kiểm thêm tâm bám caster, mất mục tiêu và trail còn sống. Không dùng kết quả GameTest thay thế xác nhận hiển thị hai client. Chưa mở rộng cơ chế sang đích ARC/GRAVITY.
