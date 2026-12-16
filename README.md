# South Plus Watch (Android)

Bản port Android của `SouthPlusWatch.cs` (Windows): theo dõi South Plus, báo động ngay khi mở đăng ký.

## Build APK bằng GitHub
1. Tạo repo mới trên GitHub, tải **toàn bộ nội dung** của thư mục này lên (nhớ cả thư mục `.github`).
2. Vào tab **Actions** -> workflow **Build APK** (tự chạy khi push; hoặc bấm *Run workflow*).
3. Khi xong, mở lần chạy đó -> mục **Artifacts** -> tải `SouthPlusWatch-apk` -> giải nén ra `app-debug.apk` và cài lên điện thoại.

## Dùng
- Mở app -> cho phép thông báo -> bấm **Bắt đầu theo dõi**.
- Bấm "Tắt tối ưu hóa pin" và "Hiển thị trên ứng dụng khác" để app chạy nền ổn định.
- Muốn nhận tin về điện thoại khác: nhập Telegram Bot Token + Chat ID (hoặc Webhook).
