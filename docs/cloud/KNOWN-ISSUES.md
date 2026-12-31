# Điều kiện còn thiếu

226/228 GET ấm. 1 user 35/36 p95 1191 ms, 3 user 71/72 p95 993 ms, 5 user 120/120 p95 979 ms nhưng mượn Auth p95 117,65 ms. Không gộp để vượt ngưỡng từng mức. Chỉ chạy lần lượt 1/3/5 Owner, năm tenant, nghỉ 2–4 giây, sáu GET chia đều, chưa đại diện tải ghi dài.

- Auth commit gặp socket timeout, Gateway hết thời gian đọc và từ chối trước dispatch. Một mẫu khác Auth trả 200 với validForMillis=595 khi Gateway đã dùng 598 ms, Denied dòng 135. Không chứng minh TTL của lỗi Order cũ 585 ms. Không nới TTL hoặc timeout.
- Validation 3 giây nghỉ trung vị 61 ms, mở vật lý lạnh 2071 ms. Chưa có bằng chứng cạn pool là chính. Số dư Inventory 9 vòng JDBC, giữ tới 883 ms. Count và page tại DB dưới 1 ms trên 100 nguyên liệu. Không thấy N+1 hay khóa trong mẫu nhỏ. Không thêm index theo suy đoán.
- Nhiều bộ ứng dụng nhân số connection, worker và quota. Chưa chứng nhận retry, outbox, quyền EXECUTE, cách ly mọi chi nhánh, revocation khi mất Redis, TLS tới Redis thật hoặc MFA sau phục hồi state. Cần bảo vệ cả file state lẫn môi trường tiến trình. Không dùng state QA cho Local.
- Ngân sách nội bộ Neon 80 CU-hours, 0,8 GB lưu trữ, 4 GB egress/tháng. 0,25 CU chạy liên tục 30 ngày là 180 CU-hours. Dừng worker và grant sau phiên. Không giữ thức. R2 còn lưu trữ và giới hạn truy cập, không xóa object. Kiểm tra console trước khi tiếp tục.

## Redis

LoginAttemptServiceImpl dùng Lua INCR/EXPIRE/SET/DEL để khóa đăng nhập. Gateway dùng RedisTokenBucketRateLimiter với Lua và TTL. TableLockService và PrintDispatchLockService dùng khóa. Kitchen có sức khỏe trạm, phát sự kiện và Pub/Sub khi bật kitchen.redis.pubsub-enabled. AI có quota OCR bằng Lua, SalesAssistant, kiểm tra thêm VietQR trước demo. Không thấy Spring Session Redis, @Cacheable hoặc Redis Streams trong đường chạy khảo sát. JWT và quyết định thu hồi vẫn do Auth kiểm với PostgreSQL. Scheduler/outbox không được thay bằng Redis.

[Upstash Free](https://upstash.com/docs/redis/overall/billing) công bố 500K lệnh/tháng, kiểm lại quota dữ liệu trên console. [RESP, Lua và Pub/Sub](https://upstash.com/docs/redis/overall/compatibility) là cơ sở đánh giá, dùng [TLS](https://upstash.com/docs/redis/features/security) qua Lettuce. Chưa kiểm chứng script nhiều key, độ trễ TTL, reconnect subscription, hành vi khi vượt quota, lock và rate limit trên tài khoản thật. Dùng Redis riêng, không flush, không tự đăng ký nâng gói.
