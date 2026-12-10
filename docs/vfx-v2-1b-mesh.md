# RunRender VFX v2 · Ribbon 1B và Mesh v2

Nhánh thử nghiệm tiếp nối [mốc Ribbon 1A](ribbon-v2-1a.md). Xem cách cấu hình trong [Ribbon 1B](ribbon-v2-1b.md) và [Mesh v2](mesh-v2.md). Những mẫu sau chạy độc lập, không gắn vào gameplay và không thay thế hiệu ứng đã có.

## Thử trong game

| Lệnh | Nhìn gì |
|---|---|
| `/vdf play runrender:ribbon_test/wind_helix` | Dải gió xoắn có hai mặt cắt vuông góc. Đổi góc nhìn: dải không tự xoay theo camera; các vệt theo chiều dài không mất màu khi UV vượt 1. |
| `/vdf play runrender:ribbon_test/flame_stream` | Dòng lửa dạng ống có texture cuộn. Kiểm tra mép nối UV và xem có nhảy khi các điểm cũ hết tuổi không. |
| `/vdf play runrender:mesh_test/crystal_rise` | Tinh thể hiện từ đáy lên; đường biên có nhiễu và viền sáng trên đường GPU. |
| `/vdf play runrender:mesh_test/crystal_erosion` | Tinh thể tan từ đỉnh xuống. Khi dùng đường vanilla, đáy không trượt dù mesh co theo trục đứng. |

Với Mesh, so `/vdf shaders gpu` và `/vdf shaders vanilla` **khi tắt shader pack** để ép hai đường thay nhau. Sau đó bật shader pack thật và trả `/vdf shaders auto` để kiểm tra phát hiện Iris. Bản vanilla chỉ co theo Y và giảm alpha, không có viền dissolve per-pixel. Cuối buổi trả về `auto`. Ribbon không thêm GLSL và không cần ép chế độ shader.

## Nghiệm thu

- Chạy lại `crescent_slash` ở cả phase `baseline` và `slash`. So cùng vị trí, góc nhìn, số lượt cast/lặp và cảnh. Kiểm tra reload tài nguyên, đổi chiều không gian và quay quanh cả dải lẫn tinh thể.
- Đo trên **1920×1080, NVIDIA GeForce RTX 3050 Ti Laptop GPU**, tắt shader pack khi đo chuẩn. Warm-up 10 giây, đo ít nhất 30 giây mỗi lượt; ghi frame time p95 (mục tiêu ≤ 16,7 ms), số quad và heap của từng bước VFX. Bật `/vdf perf on` để xem số liệu VFX; dùng profiler khung hình để đo p95 toàn khoảng. Khi thử Iris, ghi tên/phiên bản shader pack và đo riêng.
- Build và kiểm tra tĩnh không thay được bước xem hình trực tiếp: khớp chiều mọc với mặt đất, không có vệt hở trên CROSS, không giật/tắt đường texture ở mốc cuộn, và hiệu ứng cũ không đổi nếu không chọn tính năng mới.

## Kiểm tra tự động

`./gradlew :core:check :engine:check :packlint:lintRunRenderPack :build`

`./gradlew -I src/integrationTest/immunity.gradle :runGameTestServer`
