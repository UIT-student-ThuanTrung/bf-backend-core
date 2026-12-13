# Cấu hình khóa ký JWT RS256

## Auth

Cấp một cặp RSA mới cho từng môi trường qua kho bí mật. Dùng RSA từ 2048 bit, khóa bí mật PKCS#8 và khóa công khai X.509 SubjectPublicKeyInfo. Chọn mã khóa mới bằng `JWT_KEY_ID`. Các replica Auth trong một môi trường phải dùng cùng cặp và mã khóa. Chỉ Auth được đọc khóa bí mật.

- Ưu tiên gắn hai tệp chỉ đọc bên ngoài checkout và thư mục build. Đặt `JWT_PRIVATE_KEY_PATH` và `JWT_PUBLIC_KEY_PATH` thành đường dẫn tuyệt đối hoặc URI `file:`.
- Có thể cấp trực tiếp `JWT_PRIVATE_KEY_PEM` và `JWT_PUBLIC_KEY_PEM` qua cơ chế quản lý bí mật của môi trường. Với mỗi khóa, nội dung PEM được ưu tiên hơn đường dẫn.
- Không lưu khóa trong Git, tài nguyên ứng dụng, ảnh container, log, artifact hoặc tham số dòng lệnh. Không sao chép cặp cũ ra ngoài rồi dùng lại.
- `RsaKeyProvider` kiểm tra chữ ký lúc khởi động. Nếu thiếu khóa, sai định dạng, cặp không khớp hoặc khóa công khai trùng khóa đã lộ, Auth dừng khởi động. JWKS chỉ công bố khóa công khai. Không có khóa dự phòng từ classpath hoặc tự sinh trong runtime.

## Dịch vụ xác minh

Gateway và AI dùng `AUTH_SERVICE_JWKS_URL`. Table WebSocket dùng `TABLE_WEBSOCKET_JWT_JWK_SET_URI`. Recipe ưu tiên `AUTH_JWKS_URI`, nếu trống phải cấp `JWT_PUBLIC_KEY_LOCATION` trỏ tới tệp công khai bên ngoài. Chỉ cấu hình JWKS từ Auth đáng tin cậy của đúng môi trường. Kiểm tra cả cấu hình Spring ghi đè các biến này.

## Xử lý khóa đã lộ

1. Kiểm kê từng replica, tệp gắn ngoài, ảnh cũ, JWKS và bộ nhớ đệm của các dịch vụ xác minh. Xác định môi trường từng tin cậy khóa bị lộ.
2. Điều phối việc thay cặp và mã khóa tại Auth, thay tệp công khai tĩnh và làm mới cache trên toàn bộ bên xác minh. Không giữ khóa bị lộ trong danh sách tin cậy chuyển tiếp. Không dùng lại ảnh cũ chứa khóa.
3. Kiểm tra JWKS không còn khóa cũ. Kiểm tra token mới được chấp nhận và token cũ bị từ chối trên mọi kênh. Xử lý phiên bị ảnh hưởng theo quy trình sự cố. Ghi nhận môi trường, thời điểm và kết quả, không ghi token hoặc khóa.
4. Thay đổi source không thay khóa đang chạy và không xóa lịch sử Git. Chỉ mở lại gate khi chủ hệ thống xác nhận phạm vi và xử lý xong.

## Kiểm thử

Các context Spring của Auth dùng cặp tạm trong bộ nhớ ở test classpath. Các bài kiểm thử dịch vụ thật tạo tệp tạm riêng và cấp đường dẫn cho các replica. Không chép khóa kiểm thử sang môi trường vận hành.
