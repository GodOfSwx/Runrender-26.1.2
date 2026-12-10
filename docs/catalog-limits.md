# Nạp và đồng bộ catalog skill

- `/skill validate all` kiểm tra mà không thay đổi gameplay. `/skill reload` chỉ thay catalog và thông báo runtime khi không còn lỗi; cảnh báo không chặn reload. Khi có lỗi, lệnh trả về 0, ghi số skill cũ còn hoạt động và không làm mới trạng thái người chơi.
- Khi khởi động hoặc dùng `/reload`, lỗi catalog làm bước chuẩn bị datapack thất bại thay vì công bố một tập skill thiếu. Hãy sửa lỗi được báo rồi nạp lại.
- Mỗi lượt nạp/validate đọc tối đa **1 MiB mỗi file**, **16 MiB tổng dữ liệu JSON chưa nén**, **4.096 tài nguyên** (config, skill, reaction, passive). Một chuỗi `extends` được có tối đa **32 liên kết cha**.
- Giao thức catalog hiện tại hỗ trợ tối đa **256 skill chơi được**, không tính template `abstract`. ID và display name mỗi skill có tối đa 128 đơn vị UTF-16. Pack vượt mức sẽ nhận lỗi thay vì âm thầm mất các mục trên client.
