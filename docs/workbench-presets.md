# So sánh tham số VFX bằng ô A/B

1. Mở Workbench bằng **F8**, phát VDF có tham số (ví dụ `runrender:phases_params`), rồi dừng hoặc kéo thanh thời gian tới pha cần so sánh.
2. Bấm **Tham số → Lưu A**. Ô A lưu *toàn bộ giá trị tham số đã áp dụng* của riêng VDF đó, không chỉ tham số đang chọn.
3. Sửa một hoặc nhiều giá trị, bấm **Áp dụng** sau mỗi lần sửa, rồi **Lưu B**. **Dùng A** / **Dùng B** đổi bộ tham số ngay tại cùng pha và thời điểm của preview. Chưa áp dụng giá trị đang gõ thì các nút preset tạm khóa.
4. **Xong** trở về Workbench. Nếu trước đó đang phát thì preview tiếp tục; nếu đang dừng thì vẫn dừng. Nếu chưa phát VDF thì bộ được chọn áp dụng cho lần phát tiếp theo.

Việc đổi ô không đổi camera, vị trí đặt, góc xoay hay chế độ gắn entity. Nên chọn neo cố định nếu muốn giữ nguyên cảnh khi entity di chuyển. A/B không lưu ảnh, góc camera, world hay bản sao của datapack. Ô nhớ theo từng VDF trong phiên chơi, xóa khi rời máy chủ/world; bấm **Lưu** lần nữa để ghi đè. Nếu bộ đã lưu không còn hợp lệ sau khi tài nguyên thay đổi, Workbench giữ nguyên preview; lưu lại ô để cập nhật.
