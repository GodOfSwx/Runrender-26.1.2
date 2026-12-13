# Chốt rà soát runtime RunRender 26.1.2

Phạm vi: các mục có thể tái hiện và kiểm chứng headless trên nhánh `fix/runtime-audit-headless`, tiếp nối mốc rà soát `7ee89bb`. Kết quả này **không** chứng nhận mọi tổ hợp VFX, hình ảnh GPU/Iris, TPS hoặc 120 FPS. Chưa merge vào `main`. Trail LOD vẫn là thử nghiệm riêng. Bài đo cấp phát playback trên JVM mặc định từng dao động ở vài lượt; ngưỡng 0 byte không được đổi. Đối chiếu lần chạy lại trên đúng commit nếu test này không ổn định.

## Đã xử lý và có kiểm thử

| Nhóm | Các ca đã được khóa bằng kiểm thử hoặc phép đo headless |
| --- | --- |
| Gameplay và HUD | Refund/lock khi reload windup, buffer charge và nhả phím, settle combo, chọn skill khi HUD cũ, giá động và giá recast, cửa sổ recast qua stage, giới hạn stage khi chuyển, lọc và xếp hạng cylinder/beam. |
| Quỹ đạo và tương tác | GRAVITY cắt đúng tầm 3D, đường ngắm GRAVITY/ARC dùng tốc độ khai báo với giới hạn 255 tick mô phỏng, xử lý chuyển stage của đối tác cuối, đoạn–điểm và hai tia đã cắt theo vật cản, bán kính động trong tiếp xúc stage, tâm và biên vùng nổ khi kết thúc/recast. |
| Đồng bộ và vòng đời | START tương lai, replay vô ích do param không tồn tại, handoff tay/world/orbit/redirect, đổi nhóm người theo dõi, dọn hiệu ứng khi untrack/đổi world. Kiểm bằng fixture và GameTest; chưa chạy hai client thật trong lúc đổi chunk/dimension. |
| Mô phỏng, bộ đệm và dữ liệu | Thứ tự tín hiệu/param khi seek, đỉnh curve hẹp, thứ tự nhả tip ribbon/trail, cửa sổ phát hạt và hạt cuối phase, seed 64-bit, schema và vòng TIME=0, trần ribbon, chọn slot hạt khi đầy, bộ đệm snapshot theo loại dữ liệu, bỏ một lần sao chép ở biên tick, bỏ chỉ mục dải trùng. |
| CPU fallback, tài nguyên và Workbench | Volume camera-relative và torus lưới thưa, queue soft fallback theo target hợp lệ, dissolve giữ additive, parser OBJ và normal mặt, cache texture dùng chung alias, cách ly kết quả OBJ cũ sau reload, vòng đời upload buffer, perf CSV đánh dấu truy vấn GPU bị hủy, preview/editor cũ và bố cục Workbench nhỏ. |

## Còn lại trước khi chốt bản chơi thực tế

| Nhóm | Vì sao chưa chốt và phép thử nên dùng |
| --- | --- |
| **Hiệu năng 120 FPS** | Chưa có A/B trên thế giới chơi thật. Dùng world thật đã nạp chunk, giữ đúng tuyến camera, cấu hình và asset. Đo 0 VFX, 6 VFX nhìn thấy, rồi cùng 6 VFX ngoài màn. Đo lượt nạp chunk/lần đầu dùng OBJ riêng, không trộn với lượt đã làm nóng. Xem p95/p99 và đếm frame ≥25 ms; p99 ≤8,33 ms nghĩa là 99% frame đạt ngân sách 120 FPS, không phải cam kết không tụt. Giữ QuadBatch legacy; packed đã thua cả năm cặp trên client. |
| **Chồng alpha, depth và GPU/Iris** | Chưa sửa thứ tự alpha giữa mesh/volume và chưa xác nhận chính sách ghi depth cho texture bán trong suốt. Cần so full/half-res khi có vật cản mỏng, hai lớp gần/xa đảo vị trí, front/angle/stack, mesh scale âm 1–3 trục, và custom/vanilla/Iris. Chồng trên màn hình không chứng minh bị che; không tự bỏ các lớp trong suốt. |
| **Giảm công việc dựng hình và lấy mẫu địa hình** | Toàn-effect frustum bounds phải bao cả ribbon, trail, volume và vùng sáng; chỉ xem xét sau khi ca 6 VFX ngoài màn cho thấy lợi. Quad/draw caps là trần công việc, chưa phải bộ điều khiển frametime, và GPU CSV chỉ đo một số pass. Đo cache decal/ánh sáng ở dốc, cầu thang, block thay đổi và chunk mới trước khi chọn invalidation. Trail LOD cần A/B riêng trong world thật; không nhập vào nhánh này. |
| **Light Pool từ volume** | Quota cho envelope vô hình đã được xử lý riêng. Chưa đổi chính sách material glow so với emission; có thể là chủ đích asset. So cùng pha có/không emission, cùng mật độ và camera; không suy từ thao tác tắt Light Pool rằng đây là nguyên nhân tổng thể. |
| **Chi phí cực trị và hợp đồng tác giả** | Một số tối ưu CPU đã có số đo headless, nhưng spatial broad phase, scrub timeline dài, peak snapshot/trail và bake OBJ lần đầu chưa có số đo sử dụng thực. Không đổi chính sách GRAVITY `max_bounces` khi chưa thống nhất ý nghĩa đối với quỹ đạo, preview và nhánh va chạm; kiểm `max_range` đã xử lý riêng. |

## Chạy lượt kiểm chứng đầu tiên

1. Khi đã ở `fix/runtime-audit-headless`, chạy `git pull --ff-only` và build bằng JDK 25 như thường lệ. Dùng bản sao world chơi thật và đúng resource pack đang test.
2. Tắt VSync và shader pack, tránh giảm FPS do AFK, giữ nguyên độ phân giải/cấu hình giữa các lượt. Làm nóng cùng một cảnh trước từng lượt vì chế độ half-res có hysteresis. Chạy ít nhất ba cặp đối chứng, ghi commit, cấu hình và lưu frame CSV.
3. Xem **p99 ở 0 VFX trước** để biết ngân sách còn lại. Nếu 6 VFX nhìn thấy vượt mục tiêu và ngoài màn rẻ rõ rệt, mới ưu tiên culling; nếu chỉ pha có volume/ánh sáng vượt, đo riêng pha đó và pass liên quan. Chạy Iris/PAL và ca vật cản sau như lượt kiểm chứng tương thích, không gộp vào benchmark gốc.
