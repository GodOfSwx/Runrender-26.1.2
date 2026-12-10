# Phân thân người thi triển (`caster_echo`)

Mục tùy chọn ở cấp gốc của JSON skill, khác với nhân bản một **stage**. Đặt trên một skill có thể thi triển thành công; không có mục này thì không sinh entity.

```json
"caster_echo": {
  "mode": "REPEAT_STRIKE",
  "duration_ticks": 80,
  "interval_ticks": 12,
  "max_actions": 3,
  "amount": 2,
  "range": 6
}
```

- Sau khi cast thành công, một **mannequin của Minecraft** đứng bên cạnh với skin của người thi triển (nếu client có skin), tên có hậu tố “Echo” và viền sáng. Phân thân có UUID riêng; chỉ sao chép ngoại hình, không sao chép người chơi, trang bị, kho đồ, quyền hoặc AI. Nếu hai bên đều không có chỗ hợp lệ, skill chính vẫn thi triển nhưng không có phân thân.
- **REPEAT_STRIKE**: khi người thi triển đánh cận chiến trực tiếp trúng một mục tiêu hợp lệ, mannequin ghi nhận một mục tiêu và đánh lặp sau `interval_ticks`. Không xếp hàng thêm đòn trong lúc chờ. Sát thương cố định theo `amount`, không sao chép damage/effect của vũ khí. Kiểm tra lại tầm và tầm nhìn của cả owner lẫn mannequin, bộ lọc skill, đồng minh và PvP lúc ra đòn. Đòn lặp không phải đòn người chơi và không bỏ qua khung miễn sát thương vanilla; khoảng 12 tick là mốc phù hợp. Không hỗ trợ sao chép tùy ý một skill hay tạo chuỗi tự kích hoạt.
- **SUPPORT_HEAL**: theo chu kỳ `interval_ticks`, đứng tại chỗ niệm hồi máu `amount` cho chính người thi triển nếu đang bị thương, trong tầm và có đường nhìn. Skill phải khai báo `"target_filter":{"mode":"SELF_ONLY"}` hoặc `ALLY_AND_SELF`. Không hồi người khác. Dùng hiệu ứng hồi máu của Minecraft nên các luật điều chỉnh hồi máu vẫn có tác dụng.
- `duration_ticks` 1–300 (mặc định 80); `interval_ticks` 4–100 (12); `max_actions` 1–8 (3); `amount` >0–8 (2 điểm máu); `range` 1–12 (6 block). Giới hạn đếm **số lần thử tác động lên mục tiêu đủ điều kiện**, không hứa từng lần sẽ gây sát thương/chữa lành nếu mod khác chặn.
- Tối đa một phân thân/owner và 32/server; cast lại không làm mới phân thân. Hết thời gian/lượt, owner chết, rời world, đổi chiều, reload catalog hoặc dừng server thì dọn. Không lưu phân thân vào chunk và không ép tải chunk. Không có skill mặc định nào được bật thêm phân thân.
