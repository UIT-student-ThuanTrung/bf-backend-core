# Chuẩn bị một máy QA

Windows, PowerShell 7.4+, JDK 21, Python 3.11+, Git đầy đủ lịch sử, Docker Desktop cho neon-qa, curl.exe, mạng tới Direct 5432. Từ repo Backend chạy các lệnh sau. Không copy application-local, overrides hay state của máy khác. Giữ quyền đọc thư mục state và biến môi trường cho riêng tài khoản chạy. Dùng cửa sổ PowerShell riêng, không bật transcript hay log HTTP.

~~~powershell
./gradlew.bat bootJar
python infra/cloud/phase31.py --build
~~~

phase31.py đối chiếu byte SQL với commit 8d99ea9, tạo B29 Auth, B12 Catalog trong p31 và trích thư viện từ bootJar. Không cài B vào classpath của Docker. Các biến liệt kê ở [mẫu](../../infra/cloud/variables.example), nhập bằng secret manager hoặc Read-Host -MaskInput ở phiên riêng. BF_NEON_DIRECT_HOST là hostname Direct không scheme, không pooler. Xác nhận độc lập BF_CONFIRM_DIRECT_HOST trùng hostname QA. BF_QA_TENANT và BF_QA_BRANCH là UUID chữ thường của fixture được phép dùng cho grant.

## Database

Dùng Neon PostgreSQL 15 QA riêng. Quản trị viên chuẩn bị role bf_qa_migrator có LOGIN và quyền tạo runtime role, sở hữu tám database tên auth_db, catalog_db, order_db, kitchen_db, inventory_db, table_db, cashflow_db, recipe_db. Không dùng DB mặc định của dự án hay role chủ cho ứng dụng. Mỗi P32_<service> là mật khẩu riêng của <service>_runtime, trùng với role hiện có nếu đã tạo.

**DB đã chạy** chỉ verify. Không chạy phase31.py không tham số, không cấp migrator cho launcher. Kiểm tra runtime bao gồm đúng user/DB, RLS bật, giới hạn CONNECT, không sở hữu bảng hay đọc lịch sử. Chính sách cụ thể chỉ kiểm trực tiếp trên users và products. Không coi đây là kiểm toán toàn bộ policy.

~~~powershell
Push-Location infra/cloud
java -cp '.;p31/lib/*' Phase32 verify
Pop-Location
~~~

**Lần đầu trên tám DB trống biệt lập** kiểm tra lại endpoint, snapshot và quyền trước khi chạy. Chạy riêng trong terminal chuẩn, không pipe mật khẩu. Lệnh đầu hỏi mật khẩu migrator và chỉ áp B cho Auth, Catalog. Tiếp đó Flyway sáu DB còn lại, cấp runtime-grants.sql và quyền Catalog. Nếu có lỗi dừng kiểm tra lịch sử, không repair hoặc clean. Không áp B lên lịch sử V cũ. Nếu có migration mới, review lại công cụ pin và history trước.

~~~powershell
python infra/cloud/phase31.py
if ($LASTEXITCODE) { throw 'Baseline failed' }
Push-Location infra/cloud
try {
 $env:BF_NEON_MIGRATOR_PASSWORD=Read-Host -MaskInput
 java -cp '.;p31/lib/*' Phase32 migrate
 if ($LASTEXITCODE) { throw 'Migration failed' }
} finally { $env:BF_NEON_MIGRATOR_PASSWORD=$null; Pop-Location }
~~~

## Redis và ảnh

neon-qa dùng redis:7-alpine riêng 127.0.0.1:26380. cloud-demo dùng endpoint RESP riêng Upstash, user default, cổng 6379 và mật khẩu Redis, không dùng REST token. Tắt nâng cấp tự động tại nhà cung cấp. Spring Boot tạo LettuceConnectionFactory cho các template từ spring.data.redis.url rediss và SSL, dùng public CA cùng truststore nội bộ. Không dùng chung instance với ứng dụng khác. Kiểm PING, login, rate limit, khóa và Pub/Sub trước demo.

R2 private, biến BF_PHOTOS_ENDPOINT là https://<account>.r2.cloudflarestorage.com, region auto, bucket, access và secret cấp riêng cho Catalog, hạn chế đúng bucket. Đọc bằng GET /api/v1/products/photos/{id}, ghi multipart qua POST với Owner. Key tenants/{tenant}/products/{id}.jpg. Không public bucket, không cần CORS trình duyệt tới R2, không tạo presigned URL. Khi chuyển từ Local sang Cloud cần bảo đảm key tương ứng có sẵn, không tự đồng bộ. Không dùng setup-r2 để thử ghi lên bucket đang tạm ngưng.

## Vận hành

~~~powershell
$c='./infra/cloud/cloud.ps1'
pwsh -NoProfile -File $c check neon-qa
pwsh -NoProfile -File $c prepare neon-qa
pwsh -NoProfile -File $c start neon-qa
pwsh -NoProfile -File $c status
python infra/cloud/smoke.py
pwsh -NoProfile -File $c stop
~~~

Thay neon-qa bằng cloud-demo nếu đủ biến. check chỉ kiểm cấu hình, prepare một lần tạo TLS, JWT, MFA và grant riêng máy. Bảo quản state, không commit. start kiểm DB trước khi mở các cổng trong ports.json. Nếu bất kỳ bước nào lỗi, chạy stop ngay, kiểm tra state/logs cục bộ, không chia sẻ nguyên log. Không tự xoay khóa MFA trên tenant đang dùng. Smoke cần hai Owner tổng hợp thuộc hai tenant khác nhau. Chỉ thêm --write để tạo một nguyên liệu mới, đọc lại và kiểm tenant thứ hai không đọc được. Không xóa dữ liệu sau thử.

Thủ công sau prepare, mỗi tiến trình dùng một PowerShell tại gốc repo với cùng biến. Chạy `./infra/cloud/cloud.ps1 manual neon-qa grants`, giữ nguyên phiên, chuyển vào infra/cloud/state, chạy dòng lệnh in ra. Lặp với auth, catalog, recipe, table, cashflow, inventory, kitchen, order, ai, gateway sau khi service phụ thuộc sẵn sàng. Dừng thủ công bằng Ctrl+C từng cửa sổ theo thứ tự ngược rồi dùng stop cho Redis do công cụ bật. Không chạy đồng thời với launcher. Chỉ thao tác trên loopback. Khi dừng kiểm tra status, container, session DB và trạng thái idle qua console, không ping định kỳ.
