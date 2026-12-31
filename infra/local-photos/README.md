# Kho ảnh sản phẩm Local

Catalog dùng S3 path-style. Profile local và mặc định chỉ chọn SeaweedFS trên 127.0.0.1:28333, bỏ qua các biến bf.photos cũ. Chỉ Gateway phục vụ người dùng. Không cấp S3 credential cho trình duyệt hoặc mở cổng kho ra LAN. Khóa API tương đối /api/v1/products/photos/{photoId}, object tenants/{tenantId}/products/{photoId}.jpg. Không đổi schema, migration hay image_url.

Chọn [SeaweedFS 3.97](https://github.com/seaweedfs/seaweedfs/releases/tag/3.97) qua [Docker](https://github.com/seaweedfs/seaweedfs/blob/master/docker/README.md), [Apache 2.0](https://github.com/seaweedfs/seaweedfs/blob/master/LICENSE), đúng digest đã thử trên máy Windows x64. [MinIO Community](https://github.com/minio/minio) AGPLv3 đã lưu trữ repo và chuyển sang phân phối mã nguồn. Không chọn filesystem vì Catalog đã có AWS SDK, SeaweedFS tương thích và có sẵn trên máy demo. Pin để tái lập, chưa chứng nhận bản này cho Internet hoặc production.

## Máy mới

Dùng Docker Desktop Linux containers, Python 3.11+ và JDK 21. Từ repo Backend trên nhánh feature/local-storage, dùng virtualenv riêng ngoài Git. Tải trước khi cần chạy offline.

~~~powershell
python -m pip install -r infra/local-photos/requirements.txt
docker pull chrislusf/seaweedfs:3.97@sha256:bb05d66d2963b1cc48073190781c3dd29e2c4c88a2ae2986bf58e38c86d89c6e
python infra/local-photos/photos.py up
~~~

Lệnh up tạo IAM ngẫu nhiên tại ~/.bf/local-photos/iam.json, khóa riêng cho Catalog trong catalog.properties cùng thư mục, volume bf-local-photos_photos và bucket bf-menu. Không chia sẻ các tệp này. Đảm bảo user chạy Python và Java trùng nhau. Mỗi máy dùng một bộ, không dùng chung port với container S3 cũ. Thu hồi quyền đọc thư mục này của người dùng khác trên máy dùng chung. Chạy lại up sau khi bật Docker. Lệnh stop dừng storage, giữ dữ liệu. Không dùng down -v.

- Chạy thủ công theo cấu hình TLS, grant, PostgreSQL, Redis và hướng dẫn Local hiện có. Dùng profile local cho Catalog. Không cần sao chép khóa R2 vào application-local. Nếu thiếu catalog.properties khi khởi động, API ảnh sẽ không khả dụng. Khởi tạo rồi restart Catalog. Kiểm tra bằng Owner upload JPEG/PNG tối đa 5 MB, mở lại danh sách và Sửa món. Ảnh upload mới theo quy tắc cũ được chuyển thành JPEG tối đa 640 px.
- Launcher cá nhân nằm ngoài repo. Chạy up trước rồi ../start-local.cmd --no-browser nếu có launcher. Bản launcher cũ có thể tự nạp R2, cần tắt bước nạp đó hoặc dùng cách thủ công. Không chạy setup-r2. Nếu launcher cũ đã lưu cấu hình Cloud, bảo toàn file riêng an toàn ngoài đường dẫn tự nạp.
- Chưa có ảnh hoặc chưa có backup khớp DB, đăng nhập Owner tạo ảnh qua Admin bằng JPEG/PNG được phép. Với bản sao DB demo, cần xin riêng thư mục backup ảnh tương ứng. Git không phân phối dữ liệu. Không nhập ảnh người dùng thật làm mẫu.

## Backup và khôi phục

Dừng các tác vụ ghi, giữ PostgreSQL và storage chạy. Chọn thư mục mới ngoài repo, có quyền riêng tư. Trong PowerShell tạo backup Catalog và object cùng thời điểm. PostgreSQL cần đủ role owner, runtime, role policy và đúng tenant. Nếu sao lưu cả hệ thống, lưu riêng 7 DB còn lại, role và khóa mã hóa theo quy trình nhóm. Các tệp này chứa dữ liệu nhạy cảm.

~~~powershell
$dest=Join-Path $HOME ('bf-backup-'+(Get-Date -Format yyyyMMdd-HHmmss))
New-Item -ItemType Directory $dest
python -c "import sys, subprocess as sp; f=open(sys.argv[1],'xb'); sp.run(['docker','exec','bf-team-local-postgres-1','pg_dump','-U','team_local_admin','-Fc','catalog_db'],stdout=f,check=True); f.close()" "$dest/catalog.dump"
python infra/local-photos/photos.py backup "$dest/photos"
python infra/local-photos/photos.py keys "$dest/keys.txt"
python infra/local-photos/photos.py check "$dest/keys.txt"
~~~

Kiểm mã thoát và file sau mỗi bước. Dùng pg_restore --list để kiểm tra mục lục và chuẩn bị role trong cluster biệt lập. Chỉ phục hồi vào DB mới trống, ví dụ pg_restore --exit-on-error -U ADMIN -d catalog_db catalog.dump trên server thử. Không ghi đè DB đang dùng. Khởi tạo kho mới bằng up, sau đó chạy:

~~~powershell
python infra/local-photos/photos.py restore "$dest/photos"
python infra/local-photos/photos.py check "$dest/keys.txt"
~~~

Backup gồm manifest SHA-256, user metadata và byte gốc. Restore kiểm hash, từ chối khóa sai cấu trúc, giữ nguyên file đã giống, dừng với mã lỗi nếu có xung đột. Thao tác theo từng object, không rollback tự động cả lô. Chỉ tin backup có nguồn hợp lệ. Giữ bản cũ để chuyển lại nếu cần. Đổi ảnh món tạo UUID mới, gỡ bằng Không dùng ảnh và lưu. Không xóa object cũ tự động vì có thể còn tham chiếu khác.

## Nhập từ R2 chỉ khi được phép

Tách khỏi runtime. Dùng phiên riêng với quyền chỉ đọc và BF_PHOTOS_ENDPOINT, BF_PHOTOS_ACCESS, BF_PHOTOS_SECRET, BF_PHOTOS_BUCKET cung cấp qua secret manager. keys chỉ SELECT đường dẫn riêng đúng dạng trong Docker nhóm. Kiểm lại tenant và quyền trước khi dùng danh sách. plan chỉ HEAD, kiểm tổng byte và số lỗi trước khi import. Không dùng key của tenant khác. Không tải hàng loạt bucket.

~~~powershell
python infra/local-photos/photos.py keys "$HOME/photos-approved.txt"
python infra/local-photos/photos.py plan "$HOME/photos-approved.txt"
python infra/local-photos/photos.py import-r2 "$HOME/photos-approved.txt"
python infra/local-photos/photos.py check "$HOME/photos-approved.txt"
~~~

Chỉ ghi vào S3 loopback, kiểm byte và user metadata khi đọc lại. Thiếu ảnh hoặc sai loại trả mã lỗi kèm key. Không chép ACL, lịch sử phiên bản hoặc secret. Đóng phiên chứa biến R2 sau khi dùng.

## Giới hạn đã biết

Ảnh thuộc tenant, dùng chung giữa branch theo quyền Catalog hiện có. Owner upload, Owner/Manager/Cashier/Waiter đọc. Không thay quy tắc thu hồi quyền, login hoặc contract. URL tương đối phù hợp proxy cùng origin. Máy demo hiện chỉ bind loopback, chưa xác nhận thiết bị LAN. Chưa xác nhận mất Internet toàn máy. Chỉ kiểm Edge chặn mạng ngoài khi đăng nhập và xem ảnh, Catalog dùng DNS localhost khi thử ghi. Không coi là phê duyệt merge dev.
