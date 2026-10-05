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

