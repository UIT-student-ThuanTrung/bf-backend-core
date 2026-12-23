# Hướng dẫn Khởi động & Kiểm tra Backend trước khi Test

Tài liệu này dùng để khởi động và kiểm tra nhanh toàn bộ cụm Backend (`bf-backend-core`) chạy bằng Docker Compose + Cloudflare Tunnel trước khi test với Frontend trên Vercel.

Chạy toàn bộ các lệnh PowerShell dưới đây tại thư mục gốc `D:\bf-backend-core`.

---

## 1. Khởi động toàn bộ Backend + Cloudflare Tunnel

```powershell
docker compose --env-file infra/.env.prod -f infra/docker-compose.prod.yml --profile tunnel up -d
```

*(Nếu cần rebuild image sau khi sửa code, thêm `--build` ở cuối lệnh.)*

---

## 2. Checklist 4 bước kiểm tra trước khi test

### Bước 1: Kiểm tra đủ 14 container đều `Up (healthy)`

```powershell
docker ps -a --filter "name=bf-" --format "table {{.Names}}\t{{.Status}}"
```

Cần đủ các container sau ở trạng thái `Up` (và `(healthy)`):

- **Hạ tầng (3)**: `bf-postgres-prod`, `bf-redis-prod`, `bf-rabbitmq-prod`
- **Cổng vào (2)**: `bf-api-gateway`, `bf-cloudflared`
- **Microservices (9)**:
  - `bf-auth-service`
  - `bf-catalog-service`
  - `bf-order-service`
  - `bf-recipe-service`
  - `bf-table-service`
  - `bf-kitchen-service`
  - `bf-cashflow-service`
  - `bf-inventory-service`
  - `bf-ai-service`

Nếu có container nào ở trạng thái `Exited` (ví dụ `bf-api-gateway`), bật lại ngay:

```powershell
docker start <tên-container>
```

---

### Bước 2: Kiểm tra `api-gateway` phản hồi nội bộ

```powershell
Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:8080/actuator/health" | Select-Object StatusCode
```

- Kết quả mong đợi: `StatusCode : 200`.

---

### Bước 3: Lấy URL Cloudflare Tunnel mới nhất & test từ Internet

```powershell
$url = (docker logs bf-cloudflared 2>&1 | Out-String | Select-String -Pattern "https://[a-z0-9-]+\.trycloudflare\.com" -AllMatches).Matches.Value | Select-Object -Last 1
Write-Host "Tunnel URL: $url"
Invoke-WebRequest -UseBasicParsing "$url/actuator/health" | Select-Object StatusCode
```

- Kết quả mong đợi: in ra `Tunnel URL: https://....trycloudflare.com` và trả về `StatusCode : 200`.

---

### Bước 4: Đồng bộ URL với Frontend (Vercel) & CORS

1. So sánh `Tunnel URL` ở Bước 3 với biến môi trường `VITE_API_GATEWAY_URL` trên Vercel (`Project → Settings → Environment Variables`).
2. Nếu khác (do `bf-cloudflared` vừa được restart):
   - Cập nhật `VITE_API_GATEWAY_URL` trên Vercel (không có dấu `/` ở cuối).
   - Vào tab **Deployments** trên Vercel và bấm **Redeploy** bản Production.
3. Kiểm tra `GATEWAY_CORS_ALLOWED_ORIGINS` trong `infra/.env.prod` có chứa đúng domain Vercel (ví dụ `https://bf-frontend-web.vercel.app`):

```powershell
Select-String -Path "infra/.env.prod" -Pattern "GATEWAY_CORS_ALLOWED_ORIGINS"
```

---

## 3. Xử lý nhanh các lỗi thường gặp

### Container báo `unhealthy` hoặc API lỗi 500
Xem 50 dòng log gần nhất của container:

```powershell
docker logs --tail 50 <tên-container>
```

### Cloudflare Tunnel báo `The remote name could not be resolved`
1. Xóa cache DNS Windows rồi thử lại:
   ```powershell
   ipconfig /flushdns
   ```
2. Kiểm tra URL có còn sống trên DNS công cộng không:
   ```powershell
   Invoke-RestMethod "https://dns.google/resolve?name=<domain>.trycloudflare.com"
   ```
3. Nếu không có `Answer` (URL đã hết hạn), restart `bf-cloudflared`, đợi ~10 giây rồi lấy lại URL mới:
   ```powershell
   docker restart bf-cloudflared
   Start-Sleep -Seconds 10
   docker logs --tail 40 bf-cloudflared | Select-String "trycloudflare.com"
   ```

---

## 4. Các đường dẫn đăng nhập Frontend để test nhanh

- **Chủ cửa hàng (Owner)**: `/login`
- **Đăng ký cửa hàng mới**: `/register`
- **Kích hoạt thiết bị tại cửa hàng**: `/device/setup`
- **Nhân viên thu ngân / bếp / kho (PIN)**: `/device/login`
- **Quản trị nền tảng (Platform Admin)**: `/platform/login`
