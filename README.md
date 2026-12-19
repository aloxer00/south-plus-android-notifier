# South Plus Watch Android v3.1

Bản port Android của **South Plus Watch v3.1** (Java, minSdk 26 / Android 8.0+, targetSdk 36, compileSdk 37), tối ưu đặc biệt cho **độ tin cậy thông báo** trong mọi điều kiện mạng (**VPN, WARP, Private DNS, proxy HTTP/SOCKS5, Wi-Fi ↔ 4G/5G, Doze mode, màn hình khóa**).

## Cơ chế chống miss thông báo
1. **Chạy nền bền bỉ**:
   - `MonitorService` chạy **Foreground Service (`specialUse`)** — không bị giới hạn 6 giờ như `dataSync` trên Android 15+.
   - `AlarmManager.setExactAndAllowWhileIdle` đánh thức định kỳ xuyên Doze.
   - `BootReceiver` tự bật lại theo dõi sau khi khởi động lại máy hoặc cập nhật app.
   - `ConnectivityManager.NetworkCallback` phát hiện đổi Wi-Fi/4G, bật/tắt VPN, đổi DNS → lập tức gửi bù hàng đợi Telegram/Webhook & kiểm tra lại sau 3 giây.
   - Checklist cấp quyền ngay trong tab **Báo động** (Thông báo, Bỏ tối ưu pin, Exact Alarm, Toàn màn hình khóa, Vượt DND).
2. **Đa tuyến mạng tự dự phòng (5 tầng)**:
   - Tầng 1: Proxy riêng (`http://`, `user:pass@`, `socks5://`).
   - Tầng 2: **DoH mã hóa đa nhà cung cấp** (`1.1.1.1`, Cloudflare, Google, Quad9) kết nối trực tiếp IP kèm **TLS SNI thật** (`SNIHostName`) và xác minh chứng chỉ SAN/RFC 6125.
   - Tầng 3: DNS hệ thống trên tuyến hiện hành (tự đi qua VPN nếu đang bật).
   - Tầng 4: **Bypass mạng vật lý ngoài VPN** (`getAllNetworks()` không có `TRANSPORT_VPN`) khi VPN lỗi hoặc bị chặn.
   - Tầng 5: **Android WebView ẩn dự phòng** cho trang nặng JS.
3. **Cảnh báo không bỏ sót**:
   - Kênh thông báo `USAGE_ALARM` vượt chế độ Không làm phiền (DND).
   - **Màn hình báo động toàn màn hình khóa** (`AlarmActivity`) kèm nút 1 chạm: `Mở trang ĐK`, `Copy User`, `Copy Pass`, `Tắt chuông`.
   - **Hàng đợi gửi bù ngoại tuyến** (`PushClient`) tự thử lại Telegram/Webhook qua cả Proxy, VPN lẫn mạng vật lý ngoài VPN khi rớt mạng đúng lúc mở đăng ký.

## Mở & Build APK
1. Mở thư mục `SouthPlusWatchAndroid` bằng **Android Studio** (hoặc cài JDK 17/21 và trỏ `JAVA_HOME`).
2. `local.properties` đã trỏ sẵn tới `C:\Users\nagisa\AppData\Local\Android\Sdk` (API 37, build-tools 36.0.0).
3. Trong Android Studio bấm **Build > Build Bundle(s) / APK(s) > Build APK(s)** (hoặc chạy `gradle assembleDebug` từ thư mục dự án).
4. Cài APK lên điện thoại, mở tab **Báo động** và cấp đủ 5 quyền trong mục **Checklist chống miss thông báo**.
