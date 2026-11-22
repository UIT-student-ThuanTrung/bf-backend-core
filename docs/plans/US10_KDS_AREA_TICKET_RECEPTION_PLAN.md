# KẾ HOẠCH TRIỂN KHAI KỸ THUẬT: US-10 (EP04)
## Tiếp Nhận Phiếu Chế Biến Theo Từng Khu Vực (Món Ăn Về Bếp, Đồ Uống Về Bar)

> **Mã User Story:** US-10 (`#7`)
> **Nhánh Git:** `feature/us-10-kds-area-ticket-reception`
> **Epic:** EP04 - Bếp / Bar (KDS)
> **Nền tảng:** KDS + Web POS
> **Mức ưu tiên (MoSCoW):** Bắt buộc | **Giai đoạn:** P1 - MVP
> **Quyết định kiến trúc liên quan:** QĐ-11 (Vai trò `KITCHEN` dùng chung cho Bếp và Bar)
> **Yêu cầu phi chức năng:** NFR-01 (Độ trễ từ lúc bấm "Gửi Bếp" đến lúc phiếu hiện trên KDS), NFR-11 (Mở rộng tenant & kết nối WebSocket đồng thời)
> **Stack công nghệ:** Spring Boot (REST/HTTP) + PostgreSQL + Spring WebSocket STOMP (`SimpleBroker`) + Redis (`StringRedisTemplate` TTL & Pub/Sub, có fallback cục bộ an toàn — không dùng RabbitMQ)

---

## 1. Mục tiêu & Tiêu chí chấp nhận
- Đơn gồm nhiều khu vực (VD: 1 Phở bò + 2 Trà sữa Tắc) được định tuyến theo cấu hình khu vực chi nhánh (US-39): Phở bò về KDS Bếp, Trà sữa Tắc về KDS Bar theo thời gian thực kèm bàn/số đơn, tên món, biến thể, tùy chọn, topping và ghi chú.
- Mỗi màn hình KDS chỉ xem và subscribe đúng khu vực mình được phân công (QĐ-11); Thu ngân xem toàn bộ phiếu của đơn trên mọi khu vực.
- Phiếu sắp theo thứ tự vào (`receivedAt ASC`), có âm báo (`hasSoundAlert = true`) và kèm snapshot phiếu ngay trong sự kiện `NEW_TICKET` (NFR-01).
- Khi KDS mất kết nối và kết nối lại: gọi `GET /api/v1/kitchen/stations/{prepAreaId}/sync` tự tải đầy đủ các phiếu chưa hoàn tất (`QUEUED`, `IN_PROGRESS`, `READY`) và phiếu có cảnh báo hủy/sửa chưa xác nhận.
- Món bị hủy/sửa (US-29) và chuyển bàn hiển thị nổi bật trên KDS (`ITEM_CANCELLED`, `ITEM_MODIFIED`, `TABLE_MOVED`, `hasUnacknowledgedAlert = true`) cho đến khi bếp bấm xác nhận (`acknowledge-alert`).
- Phương án dự phòng: theo dõi KDS online/offline bằng Redis TTL heartbeat (`kds:station:online:...`); khi KDS trạm offline, tự đánh dấu `fallbackPrintTriggered = true` và phát cảnh báo `KDS_FALLBACK_PRINT_REQUIRED` về POS để in phiếu bếp dự phòng.

## 2. Tóm tắt thay đổi kỹ thuật
- **`catalog-service`:** Mở rộng `SalesQuoteResponse` & `OptionQuote` bổ sung `productId`, `categoryId`, `productName`, `variantName`, `optionName`, `optionGroupName`.
- **`order-service`:** Mở rộng `Order.Quote` & `Order.Option` tương thích ngược, tích hợp `POST /internal/v1/kitchen/route-items` trong `OrderService.send()` để tách `ticketId` theo US-39, gửi kèm `tableId`/`orderCode`, và bổ sung `OrderOutbox.dispatchAsync()` giảm độ trễ gửi bếp (NFR-01).
- **`kitchen-service`:**
  - Flyway `V4__us10_kds_alerts_and_station_sync.sql`.
  - Sửa bug `KitchenTicket.updateStatusFromItems()` khi toàn bộ món bị hủy (`CANCELLED`).
  - Hoàn thiện `InternalKitchenReceiverController` (`/receive`, `/cancel-item`, `/modify-item`, `/move-table`) phát WebSocket nổi bật + full ticket snapshot.
  - Bổ sung `KdsStationHealthService` (Redis TTL + local fallback) và `KitchenRedisPubSubConfig` (Redis Pub/Sub fan-out + local fallback cho NFR-11).
  - Siết chặt QĐ-11 trên cả REST (`KitchenTicketServiceImpl.getTickets`) và WebSocket (`KitchenWebSocketAuthChannelInterceptor`).
  - Bổ sung APIs: `/stations/{prepAreaId}/sync`, `/stations/{prepAreaId}/heartbeat`, `/stations/{prepAreaId}/health`, `/orders/{orderId}/tickets`, `/items/{ticketItemId}/acknowledge-alert`.
- **`api-gateway`:** Bổ sung `Kitchen Service` vào `springdoc.swagger-ui.urls`.
