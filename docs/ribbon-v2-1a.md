# Ribbon v2 · Mốc 1A

Mẫu `runrender:ribbon_test/crescent_slash` là dải cong trong không gian 3D, không quay theo camera. Khi chọn `SURFACE + SLASH`, client dùng texture procedural và `RenderTypes.entityTranslucentEmissive` ở cả hai chế độ Iris bật/tắt. Lợi: không cần GLSL/RenderPipeline riêng và dùng đường render chuẩn; đổi lại, hiệu ứng phụ thuộc vào thứ tự lớp trong suốt, không đọc framebuffer và vẫn cần test từng shader pack. `AUTO` không đổi cách dựng dải, blend hay texture.

- `subdivisions` (1–4, mặc định 1) chia mỗi đoạn giữa hai mẫu sau khi nội suy snapshot. Dải 2 điểm vẫn là một đoạn thẳng. Dải SLASH tối đa 128 điểm nguồn/256 điểm xuất mỗi strip; hạ mức chia dựa trên giới hạn nguồn đã cấu hình, không cắt đầu/đuôi và không đổi mật độ khi điểm hết tuổi.
- `edgeSoftness` (0–1, mặc định 0,35) điều chỉnh vùng taper: đầu theo khoảng cách đến điểm mới nhất, đuôi theo tuổi từng điểm. Bằng 0 thì không thêm taper ngoài các curve có sẵn. SLASH dùng texture của style với UV hữu hạn, bám khoảng cách tích lũy để texture không nhảy khi mất điểm đuôi; `texture`/tile/blend của đường cũ vẫn áp dụng với `AUTO`.
- Không có thay đổi gameplay, shader tùy chỉnh, `CROSS`, UV scroll, twist hoặc Mesh.

## Thử và đo A/B

1. Chạy client ở framebuffer 1920×1080 trên NVIDIA GeForce RTX 3050 Ti Laptop GPU; tắt VSync và shader pack, đối chiếu thiết lập còn lại với AGENTS.md. Dùng cùng bản đồ, vị trí và camera cho hai lượt.
2. Thử một lần bằng `/vdf play runrender:ribbon_test/crescent_slash`. Nhìn từ trên và từ hai bên; chú ý lúc dải ngắn dần và điểm cũ hết tuổi. Thử reload tài nguyên và đổi chiều không gian để kiểm tra texture được tạo lại đúng.
3. Cùng điểm đứng/góc nhìn: `/vdf phase runrender:ribbon_test/crescent_slash baseline` (đường AUTO) rồi `/vdf phase runrender:ribbon_test/crescent_slash slash` (đường mới). Hai phase dùng cùng quỹ đạo, thời lượng và curve. Dừng lượt trước bằng `/vdf stop` để không chồng mẫu. Nếu đo tải cao, chạy cùng số bản sao ở cả hai lượt. Bật `/vdf perf on`, bỏ 10 giây warm-up, `/vdf perf reset` rồi đo mỗi lượt 30 giây. Ghi tổng quad, heap của từng bước VFX và frame time p95 (mục tiêu ≤ 16,7 ms). Dùng profiler frame time nếu cần lưu phân vị của cả 30 giây, không chỉ cửa sổ gần nhất trên HUD.
4. Lặp kiểm tra hình ảnh với Iris; ghi tên + phiên bản shader pack. Chưa mở Mốc 1B khi chưa nghiệm thu hình và hiệu năng của 1A.

## Kiểm tra tự động

`./gradlew :core:check :engine:check :packlint:lintRunRenderPack :build`

`./gradlew -I src/integrationTest/immunity.gradle :runGameTestServer`
