# AutoPlayer TV (Android TV Box / Amlogic S905Y4)

Ứng dụng phát video tự động chuyên dụng cho Android TV Box (đã kiểm thử thực tế trên chip **Amlogic S905Y4**, Android TV 14 / 32-bit `armeabi-v7a` và 64-bit `arm64-v8a`).

## Tính năng chính (v1.5)
- **Phát video cục bộ (`.mp4`, `.mkv`, `.webm`, `.mov`, `.avi`, `.m4v`, `.ts`)** qua Local HTTP/1.1 Server (`206 Partial Content`) tích hợp sẵn, kèm tự động fallback sang `VideoView` phần cứng Android cho các codec HEVC/H.265.
- **Tự động chạy Offline khi mất Internet**: Khi rớt mạng Wi-Fi hoặc mất Internet quang (`ConnectivityManager` + bộ canh kẹt buffer), ứng dụng tự động bỏ qua toàn bộ các link YouTube/online và phát nối tiếp ngay các file video có sẵn trên bộ nhớ máy / USB; khi có mạng lại sẽ tự phát bình thường.
- **Tìm kiếm & phát clip / playlist YouTube**:
  - Nút **Tìm clip YouTube / Thêm link** tìm trực tiếp không cần API Key, hoặc dán link YouTube / video trực tuyến.
  - Tự động Pre-Buffer trước 3 phút cho bài online/YouTube kế tiếp.
- **Quản lý Playlist linh hoạt**:
  - **Quét Folder** trên bộ nhớ trong `/sdcard` hoặc USB và lưu ra `/sdcard/AutoPlayerTV/playlist.txt`.
  - **Mở Playlist** có sẵn (`.txt`, `.m3u`, `.m3u8`).
  - Chọn bài trực tiếp trong danh sách, hỗ trợ **Tự phát** (mặc định BẬT), **Loop** (mặc định BẬT), **Random** (mặc định **BẬT**), và nút **Bật/Tắt Phụ đề YouTube** (mặc định **TẮT**).
- **Tự động toàn màn hình (không đè chữ tiêu đề) & điều khiển Remote TV**:
  - Tự vào **Full Screen** và ẩn toàn bộ nhãn tên video khi đang phát để khung hình sạch 100%.
  - Khi đang Full Screen:
    - **▲ / ▼**: Đổi video trước / tiếp theo
    - **◀ / ▶**: Tua lui / tua tới **60 giây**
    - **OK (Nút giữa)**: **Play / Pause**
    - **Back**: Thoát toàn màn hình về giao diện danh sách
- **Tự khởi động khi TV Box có điện** (`BootReceiver`).

## Biên dịch APK
Yêu cầu JDK 17, Android SDK (Platform 34, Build-Tools 34.0.0) và Gradle 8.5:
```bash
gradle assembleDebug
# Hoặc bản Release (tự dùng autoplayer-release.jks nếu có trong thư mục app/)
gradle assembleRelease
```
