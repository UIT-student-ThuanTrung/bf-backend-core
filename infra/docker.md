# Hướng dẫn khởi chạy Hạ tầng Backend (Infra)

Thư mục này chứa cấu hình Docker Compose để khởi chạy môi trường cơ sở dữ liệu và message broker dùng chung cho toàn bộ hệ thống Microservices.

### Cách khởi chạy
Mở terminal di chuyển tới thư mục `infra/` và chạy lệnh:
        docker compose up -d

### Cách tắt hệ thống 
        docker compose stop 
    
## Cách tắt và xóa các container 
        docker compose down



## 1. Database PostgreSQL qua Adminer: 
- link : http://localhost:8080
    - System: PostgreSQL
    - Server: bf-postgres
    - Username: postgres
    - Password: secretpassword
    - Database: bf_db

## 2. RabbitMQ Management
- link: http://localhost:15672
    - Username: guest
    - Password: guest

## Xác thực truy cập nội bộ trên production

Gateway cần gọi Auth qua HTTPS để kiểm tra phiên đăng nhập trước khi chuyển tiếp các API được bảo vệ. Trên máy chạy prod, dùng PowerShell 7 với Docker và OpenSSL:

```powershell
.\infra\setup-access-verification.ps1
docker compose --env-file infra/.env.prod -f infra/docker-compose.prod.yml --profile access-verify up -d access-verify-registry
```

Triển khai image Auth có cổng HTTPS nội bộ `8443` và tạo lại container Gateway để nạp cấu hình. Các client HTTP nội bộ hiện có vẫn dùng cổng `8083`. Chỉ Gateway nhận thông tin xác thực `ACCESS_VERIFY` và trust store. Registry nhận danh sách dấu vân tay SHA-256, làm mới bản đọc mỗi 30 giây và không kéo dài hạn của quyền đã cấp.

Quyền Gateway có hiệu lực 29 ngày. Để đổi trước khi hết hạn, chạy lại script với `-RotateCredential`, tạo lại `access-verify-registry` và Gateway để cả hai đọc cấu hình mới. Giữ các khóa và chứng chỉ đã tạo trong `infra/secrets` và `.env.prod`, ngoài Git.
