# 🚀 Kiến Trúc & Vận Hành Pipeline CI/CD (Continuous Integration Guide)

## 1. Tổng Quan & Triết Lý Thiết Kế (Overview & Philosophy)

Pipeline tích hợp liên tục (CI - Continuous Integration) của repository `bf-backend-core` được quản trị tập trung tại [`.github/workflows/ci.yml`](../../.github/workflows/ci.yml).

Do cấu trúc dự án là một **Multi-project Monorepo** (gồm 10 microservices, 1 shared library và cấu hình hạ tầng Docker Compose), việc chạy toàn bộ test suite và build tất cả các service cho mỗi commit nhỏ sẽ gây lãng phí tài nguyên và kéo dài thời gian phản hồi (feedback loop) của lập trình viên. 

Pipeline được thiết kế theo 3 nguyên tắc cốt lõi:
1. **Bảo Mật Đi Đầu (Security First):** Tự động rà quét mã độc, khóa riêng tư (Private Keys) và secret bị lộ trước khi biên dịch mã nguồn.
2. **Định Tuyến & Lan Truyền Thay Đổi Thông Minh (Smart Dependency Propagation):** Chỉ kiểm thử các service có sự thay đổi mã nguồn; đồng thời tự động kích hoạt kiểm thử toàn diện nếu các module dùng chung hoặc cấu hình gốc bị thay đổi.
3. **Kiểm Chứng Đóng Gói Toàn Diện (Packaging & Assembly Verification):** Không chỉ chạy Unit/Integration Tests mà còn kiểm tra quá trình đóng gói JAR thực thi (`assemble`), ngăn ngừa lỗi thiếu file cấu hình hoặc lỗi Annotation Processor khi triển khai.

---

## 2. Sơ Đồ Kiến Trúc Pipeline (CI Pipeline Flow)

```mermaid
flowchart TD
    Trigger["Kích hoạt: Push / Pull Request vào main hoặc dev"] --> JobSecurity["1. Job: security-scan\n(TruffleHog Secret Scanning)"]
    Trigger --> JobDetect["2. Job: detect-changes\n(dorny/paths-filter@v3)"]

    JobDetect --> CheckRoot{"Thay đổi ở root hoặc common-library?"}
    
    CheckRoot -- Có --> MatrixAll["Matrix: Toàn bộ 5 Active Services\n[common-library, api-gateway, auth-service, catalog-service, recipe-service]"]
    CheckRoot -- Không --> MatrixSpecific["Matrix: Chỉ các service có thay đổi\n(loại trừ infra)"]

    JobDetect --> CheckInfra{"Có thay đổi trong infra/?"}
    CheckInfra -- Có --> JobInfra["3. Job: validate-infra\n(docker compose config)"]

    MatrixAll --> JobBuild["4. Job: build-and-test (Matrix song song)"]
    MatrixSpecific --> JobBuild

    subgraph ServiceJob["Quy Trình Thực Thi Cho Từng Service Trong Matrix"]
        Step1["Set up JDK 21 (Temurin)"] --> Step2["Setup Gradle v4 (Build & Dependency Cache)"]
        Step2 --> Step3{"Service là api-gateway?"}
        Step3 -- Đúng --> StepStub["Chuẩn bị Contract Stubs catalog-service\nvào ~/.m2 local repo"]
        Step3 -- Sai --> StepTest["./gradlew :service:test"]
        StepStub --> StepTest
        StepTest --> StepAssemble["./gradlew :service:assemble\n(Xác thực đóng gói hoàn chỉnh)"]
        StepAssemble --> StepArtifact["Upload Test Reports nếu thất bại\n(Artifact retention: 7 ngày)"]
    end

    JobBuild -.-> ServiceJob
```

---

## 3. Chi Tiết 4 Giai Đoạn (Jobs) Trong Pipeline

### 3.1. Job 1: `security-scan` (Rà Quét Bí Mật Rò Rỉ với TruffleHog)
- **Công cụ:** `trufflesecurity/trufflehog@main`
- **Mục tiêu:** Quét toàn bộ lịch sử commit (`fetch-depth: 0`) để phát hiện các secret nhạy cảm (Private Key RSA, API Key, Token, DB Password).
- **Cấu hình:** Sử dụng tham số `--only-verified` để chỉ báo động khi secret thực sự hoạt động, loại trừ các chuỗi giả lập trong unit test.
- **Ý nghĩa:** Chặn đứng nguy cơ lộ chứng chỉ bảo mật của hệ thống lên kho mã nguồn công khai.

### 3.2. Job 2: `detect-changes` (Phát Hiện Thay Đổi & Lan Truyền Phụ Thuộc)
- **Công cụ:** `dorny/paths-filter@v3` kết hợp Bash Script.
- **Danh sách Active Services:** Hiện tại hệ thống có 5 thành phần cốt lõi đang hoạt động:
  ```bash
  ACTIVE_SERVICES='["common-library","api-gateway","auth-service","catalog-service","recipe-service"]'
  ```
- **Quy tắc lan truyền (Propagation Rule):**
  - **Thay đổi cục bộ tại 1 service:** Chỉ service đó được đưa vào ma trận `matrix` để chạy test. Ví dụ: Sửa `recipe-service/**` $\rightarrow$ Chỉ test `recipe-service`.
  - **Thay đổi tại `common-library`:** Vì `common-library` chứa `TenantContextHolder` và các cơ chế cô lập dữ liệu dùng chung, bất kỳ thay đổi nào tại đây đều có thể gây ảnh hưởng dây chuyền. Pipeline sẽ tự động kích hoạt kiểm thử **toàn bộ 5 active services**.
  - **Thay đổi tại cấu hình gốc (`root`):** Gồm `build.gradle`, `settings.gradle`, `gradle/**`, `.github/workflows/**` $\rightarrow$ Tự động kích hoạt kiểm thử **toàn bộ 5 active services**.
  - **Thay đổi hạ tầng (`infra`):** Kích hoạt cờ `infra: true` để chạy Job `validate-infra`. Thư mục này được loại trừ khỏi matrix build mã nguồn Java.

### 3.3. Job 3: `validate-infra` (Kiểm Tra Cú Pháp Hạ Tầng Docker)
- **Điều kiện chạy:** `${{ needs.detect-changes.outputs.infra == 'true' }}`.
- **Lệnh thực thi:**
  ```bash
  docker compose -f infra/docker-compose.yml config
  ```
- **Mục tiêu:** Xác minh tính hợp lệ của file `docker-compose.yml`, kiểm tra cấu hình biến môi trường, cổng mapping, mạng (`bf-network`) và volume mà không cần tốn thời gian kéo image thực tế.

### 3.4. Job 4: `build-and-test` (Ma Trận Kiểm Thử & Xác Thực Đóng Gói)
- **Cơ chế:** Chạy song song độc lập cho từng service trong `matrix` với `fail-fast: false` (nếu một service thất bại, các service khác vẫn tiếp tục chạy để lập trình viên thấy toàn bộ lỗi).
- **Các bước thực thi chi tiết:**

| STT | Bước Kiểm Tra | Lệnh / Action | Mục Đích Kỹ Thuật |
| :---: | :--- | :--- | :--- |
| **1** | Set up JDK 21 | `actions/setup-java@v4` (`distribution: 'temurin'`) | Đồng bộ môi trường runtime Java 21 LTS theo chuẩn dự án |
| **2** | Setup Gradle Cache | `gradle/actions/setup-gradle@v4` | Tự động cache các Gradle dependencies và build cache giữa các lần chạy, rút ngắn thời gian build từ vài phút xuống dưới 1 phút |
| **3** | Chuẩn bị Contract Stubs | `./gradlew :catalog-service:verifierStubsJar :catalog-service:publishToMavenLocal` | **Chỉ chạy khi test `api-gateway`**: Gateway cần nạp file Stub của Catalog Service để chạy Consumer Contract Test độc lập |
| **4** | Thực thi Test Suite | `./gradlew :${{ matrix.service }}:test` | Chạy toàn bộ Unit, Integration, Slice và Security tests của module |
| **5** | Xác thực Đóng Gói | `./gradlew :${{ matrix.service }}:assemble` | Đóng gói file JAR thực thi; phát hiện sớm các lỗi xung đột tài nguyên, lỗi `bootJar` hoặc thiếu mapper MapStruct |
| **6** | Lưu trữ Báo Cáo Lỗi | `actions/upload-artifact@v4` (`if: failure()`) | Thu thập thư mục HTML report và stacktrace tại `build/reports/tests/`, lưu trữ 7 ngày để hỗ trợ debug |

---

## 4. Chiến Lược Caching & Tối Ưu Tốc Độ CI

1. **Gradle Build Cache:** Hành động `gradle/actions/setup-gradle@v4` tự động nhận diện và lưu trữ `.gradle/caches` và `.gradle/wrapper`. Các dependency thư viện bên ngoài (Spring Boot, Hibernate, MapStruct, Jackson) chỉ cần tải một lần duy nhất.
2. **Matrix Parallel Execution:** Thay vì kiểm thử tuần tự từng service (tổng thời gian = $\sum T_i$), GitHub Actions khởi chạy tối đa các máy ảo runner song song, giảm tổng thời gian CI xuống bằng thời gian của service chạy lâu nhất ($\max T_i$).
3. **Tránh Chạy Dư Thừa:** Đối với các service chưa có mã nguồn (7 placeholder services), paths-filter sẽ không bao giờ đưa vào matrix nếu không có commit thay đổi.

---

## 5. Hướng Dẫn Xử Lý Sự Cố Khi CI Báo Đỏ (Troubleshooting)

### 1. Sự cố TruffleHog phát hiện Secret
- **Triệu chứng:** Job `security-scan` thất bại và in ra log cảnh báo secret.
- **Cách xử lý:** 
  - Tuyệt đối không commit file `.env`, private key, hay mật khẩu thật vào repo.
  - Sử dụng biến môi trường dạng `${VARIABLE:default_mock}` trong file `application.yml`.
  - Nếu lỡ commit, phải dùng `git rebase` hoặc `git-filter-repo` để xóa triệt để khỏi lịch sử git trước khi push lại.

### 2. Sự cố thiếu Contract Stub khi test `api-gateway`
- **Triệu chứng:** `api-gateway` báo lỗi không tìm thấy dependency `catalog-service-stubs.jar` trong kho Maven cục bộ.
- **Cách xử lý:** Bước 3 trong Job `build-and-test` đã tự động xử lý việc này thông qua cờ điều kiện `if: matrix.service == 'api-gateway'`. Nếu chạy tại máy local, hãy chạy lệnh:
  ```powershell
  .\gradlew.bat :catalog-service:verifierStubsJar :catalog-service:publishToMavenLocal
  .\gradlew.bat :api-gateway:test
  ```

### 3. Sự cố `assemble` thất bại dù `test` thành công
- **Triệu chứng:** Test vượt qua nhưng bước `./gradlew :<service>:assemble` bị lỗi.
- **Nguyên nhân phổ biến:** 
  - Lỗi annotation processor của MapStruct / Lombok khi sinh mã bytecode cho file JAR.
  - Thiếu tài nguyên tĩnh hoặc cấu hình trùng lặp trong thư mục `src/main/resources`.
- **Cách xử lý:** Kiểm tra file log lỗi build hoặc chạy trực tiếp lệnh `.\gradlew.bat :<service>:assemble` trên máy cá nhân để tái hiện.

