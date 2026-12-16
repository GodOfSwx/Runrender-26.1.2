# Checklist kiểm thử RunRender trên máy Windows

**Mã cần kiểm:** `9f7bc8d` trên nhánh `fix/headless-runrender-followups` (commit chỉ thêm tài liệu sau mốc này cũng được). Ghi SHA thực tế của build. [CI headless](https://github.com/GodOfSwx/Runrender-26.1.2/actions/runs/49908830390) đã qua build và 79 GameTest; không cần lặp CI để thay cho bài thử client.

Dùng **bản sao world**, JDK 25, cùng build cho server và hai client; không dùng world chính. Kiểm tra log renderer, độ phân giải framebuffer thực tế và trạng thái Iris. Đánh dấu *chưa chạy* nếu thiếu máy, GPU hoặc asset; không suy từ CI.

## 1. Hai client và hình ảnh

- Cài [pack audit](../packs/audit-client-motion/README.md) theo hướng dẫn: resource pack ở cả hai client, datapack ở server thử.
- Chạy `/skill cast doma_audit:motion_handoff`. A theo dõi từ đầu; B đi vào vùng tracking giữa pha quay, rồi ra/vào lại sau khi neo dừng. Kiểm tra cùng quỹ đạo, đúng điểm dừng, không nhân đôi VFX, ribbon không bị cắt đột ngột. Ghi thời điểm B vào và độ trễ hội tụ; clip ngắn nếu thấy lệch. Đây là bài kiểm hình ảnh/late join, không thay cho test codec 63/64/65 lệnh trong CI.
- Kiểm nhanh alpha, F8 và reload/resize theo [checklist sẵn có](../packs/audit-client-motion/README.md#kiểm-lại-sau-bản-sửa-alpha-và-f8). So `auto` với `vanilla` khi không có shader pack; nếu có Iris, dùng lượt tương thích riêng, ghi tên/phiên bản và không ép GPU khi shader pack đang bật.

## 2. A/B GPU: chỉ đổi nội suy mesh trì hoãn

Đo bằng **một** client, đóng client thứ hai. Chuẩn của repo: **NVIDIA GeForce RTX 3050 Ti Laptop GPU, framebuffer 1920×1080, VSync tắt, max FPS 260, render distance 12, shader pack tắt, chế độ `auto`**. Nếu máy khác, ghi cấu hình thật và đánh dấu không phải mốc chuẩn. Giữ nguyên world, vị trí/góc camera, asset, cài đặt và cách làm nóng. Dùng cụm mesh hạt neo world, xoay theo `VELOCITY`, đủ tải làm chạm ngân sách GPU mesh (512 lượt vẽ); fixture `mesh_saturated` nguyên bản chỉ giúp kiểm quota, không đủ để kiểm nội suy hướng vận tốc. Nếu chưa có cảnh phù hợp, tạo bản sao fixture trong pack thử riêng, thêm vận tốc khác 0 (và gia tốc đổi hướng) và `mesh.orientation: "VELOCITY"`; xác minh cảnh thực sự dùng đường GPU và đạt tải trước khi đo.

```powershell
.\gradlew.bat runClient -PrunrenderFairParticleMesh=true -PrunrenderDeferredParticleBasis=false
.\gradlew.bat runClient -PrunrenderFairParticleMesh=true -PrunrenderDeferredParticleBasis=true
```

Làm nóng cùng cảnh, tách lần tải chunk/OBJ đầu tiên. Thu 0 VFX làm đường cơ sở và cảnh có tải ở cả hai cấu hình; tối thiểu 3 cặp nếu đủ thời gian, xen kẽ thứ tự A/B. Dùng `/vdf perf on`, `/vdf perf vertices off`, `/vdf perf capture start` và `/vdf perf capture save` ([hướng dẫn](VFX-VERTEX-PROFILING.md)). Dùng CSV thường để so p50/p95/p99 của `frame_ns` và `extract_and_submit_cpu_ns`, đếm frame ≥25 ms. Không kết luận từ thời gian nội suy riêng lẻ vì một phần việc được dời sang cuối bước dựng hình. Nếu hình hoặc số draw/đỉnh khác giữa A/B, báo riêng trước khi kết luận nhanh/chậm.

## Gửi lại

- SHA, GPU theo log, framebuffer, phiên bản Minecraft/NeoForge/Iris và shader pack, cảnh/asset, cài đặt và số lần lặp.
- Kết quả từng ca client (*đạt / lỗi / chưa chạy*), clip hoặc log khi lỗi. Ghi riêng kết quả Iris nếu có.
- CSV gốc theo từng lượt, đặt tên như `off-6vfx-01.csv` / `on-6vfx-01.csv`, kèm số frame, p50/p95/p99 (ms) và số frame ≥25 ms. Gửi cả lượt 0 VFX để phân biệt chi phí nền với chi phí hiệu ứng.
