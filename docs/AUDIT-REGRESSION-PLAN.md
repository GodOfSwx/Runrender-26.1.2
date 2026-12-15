# Rà soát main: bản sửa và kiểm thử tiếp theo

Mốc audit: `main e8cbe7a`. Nhánh sửa tiếp nối báo cáo audit, không bao gồm trial rate 60%, tối ưu xoay mesh hạt hoặc bộ chia `516eb80`.

## Kiểm thử khi nhận nhánh

```powershell
.\gradlew.bat :core:check :engine:check :build
.\gradlew.bat -I src/integrationTest/immunity.gradle :runGameTestServer
```

- **Stage lifecycle:** Orbit 2/3/4/6 slot, vòng tròn và cung 120°, cast trực tiếp và chuyển stage. Beam contact mặc định và delay 4 tick phải hit một lần, nhả đúng slot và cast lại được. Đối chứng giữ periodic/sustain bằng các GameTest hiện có.
- **Năng lượng:** settle theo rate cũ ở đúng tick reload, kể cả rate 0 và pool đã freeze. Sau reload mới dùng rate mới. Không chỉnh phép tính HUD để che lỗi.
- **Replay/terrain/culling:** so snapshot trước và sau seek, luồng watcher mới, hai biên dò cột, đoạn Bézier đi vào frustum giữa hai mẫu. Ngoài ca headless, cần client thật để xác nhận scrub, camera và shader fallback. Với VFX load nặng, không lấy p99 của bộ đo chèn thêm làm số đo phát hành.

## Phân tích nối tiếp: handoff motion là thay đổi protocol riêng

RING + ORBIT và STATIONARY → ORBIT là **hai lỗi khác nhau**. Bản sửa phân bố góc slot chỉ xử lý lỗi thứ nhất. Ở lỗi thứ hai, stage gameplay giữ ID nhưng chỉ có Start chở mô tả orbit; gửi signal không tự đổi cơ chế di chuyển của neo. Đổi thẳng sang restart sẽ reset tuổi hiệu ứng, bỏ particle/ribbon còn sống và làm watcher mới không thể dựng lại nhánh giống người đang theo dõi.

Trước khi triển khai: định nghĩa chuyển motion có mốc tick và thứ tự rõ đối với signal/param cùng tick. Giữ định danh hiệu ứng nếu muốn giữ trail; dùng cùng dữ liệu để replay, start muộn và fork. Không đưa mô phỏng hạt lên server. Giữ giới hạn lịch sử và xác định hành vi khi log đã rút gọn. GameTest xác minh vị trí server và dữ liệu gói tin; hai client xác minh ảnh, chuyển chunk và kết nối trễ. Cũng cần fixture ORBIT → STATIONARY và WORLD_POSITION → ORBIT để phát hiện sửa chỉ một chiều.

## Ngoài phạm vi đợt này

- Không đổi render/shader, cap mesh hay chất lượng. Kiểm riêng bộ chia mesh với mesh thường + hạt, rồi mới quyết định nhập.
- GPU resize/reload đồng thời cần test môi trường tài nguyên và client. Lỗi alpha texture cần cảnh hai lớp đảo thứ tự, không suy từ số đỉnh.
- Chưa đặt hợp đồng mới cho cooldown gốc 0 hoặc cửa sổ recast một tick. Không ghép các quyết định gameplay chưa thống nhất vào thay đổi bảo toàn hành vi.

## Đợt nối tiếp: A14 và các lỗi đã tái hiện

- [A14](A14-MOTION.md): đồng bộ đổi nguồn chuyển động theo tick với ID hiện tại. Server và mọi client phải dùng cùng bản mod (protocol 13). Giữ giới hạn replay và mô phỏng 120 Hz.
- Catalog VDF chỉ phát hành lượt reload còn hiệu lực, không để lượt cũ xóa cache hoặc ghi đè preview.
- Distortion/Soft Volume thay cả bộ đệm theo giao dịch. Kiểm thử giả lập lỗi ở buffer chỉ mục và texture view không thay cho thử GPU thật.
- Va chạm trực tiếp xác nhận lại đúng entity ở bán kính lớn; không nới splash. Beam một lần trong sustain lặp hết theo delay và tail riêng, không nhận keepalive 8 giây.
- [Fixture và checklist một lượt trên client](../packs/audit-client-motion/README.md) bao gồm chuyển neo, reload/resize và chẩn đoán texture alpha. Texture alpha chưa sửa. Bộ chia mesh chỉ nằm ở nhánh thử riêng.
