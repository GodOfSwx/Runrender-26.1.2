# So sánh đường cong VFX tuyến tính và cubic

Resource pack tùy chọn, cần build RunRender có hỗ trợ `MONOTONE_CUBIC`.
Chép thư mục `packs/scalar-curve-comparison` vào `resourcepacks`, bật pack,
nhìn ngang vào khoảng trống rồi chạy `/vdf play doma_core_trials:curve_comparison`.

Hai quả cầu có cùng năm keyframe kích thước. Quả cầu trên nối keyframe bằng đoạn thẳng;
quả cầu dưới chuyển mượt giữa
các keyframe nhưng không vượt quá khoảng giá trị của hai keyframe.
Cả hai giữ nguyên đoạn bình ổn 1,62–2,16 giây và dùng cùng vật liệu.

Để xem riêng các thời điểm, mở `/vdf ui`, chọn `curve_comparison` và kéo timeline.
Hai cầu bằng nhau đúng tại các keyframe; thử khoảng 0,9 giây để thấy sự khác biệt
sau đỉnh ở 0,6 giây. Đây là demo nội suy, không phải bài đo FPS.
