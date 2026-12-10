# Theo dõi một lần cast trên server

Trong world thử, người có quyền gamemaster (cùng quyền với `/skill cast`) dùng:

```
/skill trace cast runrender:demo_conditional_impact 1.0
/skill trace show
/skill trace show 2
/skill trace clear
```

Ví dụ cần bật [datapack stage-expansion](stage-expansion.md); có thể thay bằng ID skill đã nạp.
`cast` **thi triển thật đúng một lần** như `/skill cast`: vẫn tốn năng lượng, hồi chiêu và áp dụng hiệu ứng theo luật thông thường. Nó không theo dõi lần bấm phím kế tiếp. Tham số giây tụ lực là tùy chọn (mặc định 0,75).

`show` chỉ trả cho người gọi, tối đa 8 sự kiện mỗi trang. Thời gian là số tick kể từ lúc gọi lệnh. Báo cáo hiển thị stage đầu, hướng nhìn hoặc mục tiêu khóa, mục tiêu homing/hit, điều kiện hoặc nhánh mặc định đã chọn, yêu cầu chuyển stage, giới hạn và tín hiệu stage được hệ thống VFX server chấp nhận. “Signal” không chứng minh client đã vẽ được hiệu ứng. Một nhánh được chọn có thể bị `on_kill` thay thế hoặc vướng giới hạn trước khi stage tiếp theo chạy.

Không bật trace theo mặc định. Mỗi server lưu tối đa một trace, gắn với ID một cast (kể cả salvo trễ, clone và chuyển stage dùng chung ID). Không gom các lần cast độc lập, lần lặp sustain có ID mới, hiệu ứng nền của passive hay hành động của echo. Hết stage/salvo, bị từ chối, đạt 128 sự kiện hoặc sau 600 tick thì dừng ghi. Báo cáo tự xóa sau 1.200 tick tính từ lệnh, khi reload, đổi chiều không gian, hồi sinh hoặc thoát game. Người khác không xem/ghi đè được báo cáo; chính người tạo có thể xóa hoặc bắt đầu lần mới.
