# Auto Build APK v3.0 (Android - Đồng bộ bản PC Program.cs)

Đã cập nhật và đồng bộ đầy đủ với bản PC (`Program.cs`):
- **Đè Nguồn / Đẩy code (6 & Trọn gói)**: Đẩy cả thư mục, file lẻ, hoặc gói `.ZIP` (tự giải nén cây thư mục), xóa sạch file cũ trong phạm vi đích (`/Thư mục con` hoặc gốc `/`) rồi commit và force-update nhánh bằng Git Trees API.
- **Tự động nhận diện URL GitHub / raw.githubusercontent.com** trong ô Đích đến để tự điền Owner, Repo, Branch và Path.
- **Liệt kê chi tiết toàn bộ Repo (12. DS Repo)**: In đầy đủ thông tin repo và cây thư mục/file đệ quy (`[DIR]`, `[FILE]`) của từng repository.
- **Chẩn đoán lỗi Workflow thất bại**: Tự động đọc job/step lỗi và trích lọc các dòng lỗi (`error`, `failed`, `exception`, `exit code`, `aapt`, `resource`, `##[error]`) ra log.
- **Tạo Release (10)**: Ghi kèm dấu thời gian tạo bản build giống bản PC.
