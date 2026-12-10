# Ribbon v2 · Mốc 1B

Thử trực tiếp bằng:

- `/vdf play runrender:ribbon_test/wind_helix` · `CROSS + WIND`: hai dải vuông góc bám đường xoắn trong không gian, không xoay theo camera.
- `/vdf play runrender:ribbon_test/flame_stream` · `TUBE + FLOW`: texture chạy dọc luồng lửa, mặt cắt xoắn theo quãng đường.
- `/vdf play runrender:ribbon_test/crescent_slash` · mẫu 1A; `/vdf phase runrender:ribbon_test/crescent_slash baseline` vẫn dùng `AUTO` cũ để đối chiếu.

## Tham số

| Trường | Ý nghĩa |
| --- | --- |
| `style` | `AUTO` dùng material cũ. `FLOW` có các vệt nóng cuộn liên tục; `WIND` có các sợi mảnh ngắt quãng; `BEAM` có lõi sáng, hào quang mềm. Ba style này dùng texture procedural xác định, lặp trơn dọc dải. `SLASH` giữ cách dựng 1A khi không bật cuộn hoặc xoắn. |
| `facing` | `SURFACE`, `CROSS`, `TUBE` dùng được với tính năng mới. `CROSS` chuyển khung theo đường đi, 2 quad mỗi đoạn trước ngân sách chung; không đổi `CAMERA` cũ. `SLASH` vẫn yêu cầu `SURFACE`. |
| `uvScroll` | Số vòng texture mỗi giây, có dấu, mặc định `0` (không cuộn). Dương chạy từ đuôi về đầu. Pha cuộn lấy thời gian nội suy của hiệu ứng nên dừng theo preview, không chạy theo đồng hồ hệ điều hành. |
| `twistRate` | Độ xoắn theo mỗi block quãng đường tích lũy, có dấu, mặc định `0`. |
| `tileLength` | Block trên một chu kỳ UV, mặc định 1 block khi dùng đường mới. Không đổi cách hiểu trên đường cũ. Với `AUTO`, muốn nhìn thấy UV cuộn phải đặt texture trong material. |

Kiểu mới dùng cùng shader/pipeline translucent emissive có sẵn của Minecraft: chỉ đổi sampler của riêng lượt vẽ để V thực sự là `REPEAT` (U là `CLAMP_TO_EDGE`). Không bọc từng UV ở CPU, vì sẽ làm dải nội suy ngược khi đi qua điểm nối. Không thay đổi sampler của texture dùng chung. Đổi lại đây là đường alpha translucent, không mô phỏng additive cũ, không đọc framebuffer, và vẫn phải kiểm chứng với từng gói Iris. Với dải mới, `maxPoints` giới hạn 128 điểm mẫu, spline giới hạn 256 điểm kết xuất/strip, và vẫn dùng trần đỉnh của từng VFX. Dải `AUTO` không bật tùy chọn mới giữ nguyên đường cũ.

## Nghiệm thu client

Đổi góc camera quanh mẫu gió để kiểm tra hai mặt không quay theo mắt nhìn, quan sát các mối nối và lúc texture chạy qua chu kỳ. Với luồng lửa, nhìn dọc trục ống để kiểm tra đường nối mặt cắt và quan sát khi đầu/đuôi hết tuổi. Đo 1080p theo [quy trình A/B 1A](ribbon-v2-1a.md), ghi p95 frame time, số quad và heap sau khởi động; đổi sang Iris riêng và ghi gói shader cùng phiên bản. Kiểm thử tự động hình học/headless không thay thế bước này.
