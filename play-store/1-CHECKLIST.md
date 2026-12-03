# Các bước nộp MemoCap lên Google Play

Làm lần lượt. Tài khoản cá nhân mới phải chạy **closed testing với ít nhất 12 người, liên tục 14 ngày** rồi mới xin được production. Vì vậy hãy mở closed testing sớm nhất có thể.

## A. Trước khi build (làm một lần)
1. Mở `privacy-policy.html`, thay `[EMAIL_LIEN_HE]` và `[TEN_NHA_PHAT_TRIEN]`. Đọc 2 ghi chú đầu tệp về máy chủ proxy và Gemini.
2. Đưa trang lên mạng bằng GitHub Pages: tạo repo **public** (ví dụ `memocap-privacy`) > Add file > Upload `privacy-policy.html`, đổi tên thành `index.html` > Settings > Pages > Deploy from branch `main`. URL: `https://<tên>.github.io/memocap-privacy/`. Mở thử ở cửa sổ ẩn danh.
3. Đã xong: `privacy_policy_url` trong `app/src/main/res/values/strings.xml` là https://cdanh0301.github.io/Memocap_Terms/index.html.
4. Gemini: đang dùng gói miễn phí, app và chính sách đã công bố điều này. Chỉ chọn quốc gia Việt Nam, vì điều khoản Gemini chỉ cho phép gói trả phí khi phục vụ người dùng EEA, Thụy Sĩ và Anh. Nên bật thanh toán trước khi lên production: điều khoản gói miễn phí yêu cầu không gửi dữ liệu nhạy cảm, bí mật hoặc cá nhân, và giới hạn lượt gọi dùng chung cho mọi người dùng.
5. Android Studio > Build > Generate Signed App Bundle > release, **dùng lại đúng keystore vừa tạo**. Tệp ra ở `app/release/app-release.aab`. Không dùng tệp .aab cũ (build trước lúc sửa).
6. Sao lưu keystore và mật khẩu ra nơi khác.

## B. Play Console
1. Create app: tên `MemoCap`, ngôn ngữ mặc định Vietnamese, App, Free.
2. Grow > Store presence > Main store listing: dán từ `2-STORE-LISTING.md`, ảnh trong `graphics/`. Thêm bản dịch English.
3. Policy > App content: điền theo `3-KHAI-BAO.md`.
4. Testing > Closed testing: tạo track, thêm danh sách email (nên mời 15 đến 20 người để dư), chỉ chọn quốc gia Việt Nam, upload .aab, dán release notes, Send for review.
5. Sau khi được duyệt, gửi link opt-in cho tester. Cả 12 người phải bấm tham gia, cài từ Play và **không rời nhóm trong 14 ngày**. Nhờ họ mở app nhiều lần và gửi nhận xét; ghi lại vì đơn xin production sẽ hỏi.
6. Test and release > App integrity > App signing: copy SHA-256 của **App signing key certificate** > Firebase Console > Project settings > app `com.ducanh.memocap` > Add fingerprint. Rồi Firebase > App Check: đăng ký Play Integrity cho app. Thiếu bước này, nếu proxy bắt buộc App Check, AI trên máy chủ sẽ lỗi với bản cài từ Play.
7. Hết 14 ngày: Dashboard > Apply for production. Duyệt xong: Production > Create release.

Mỗi lần upload bản mới phải tăng `versionCode` trong `app/build.gradle.kts`. `com.ducanh.memocap` không đổi được sau lần upload đầu.

## Lời mời tester (dán sẵn)
> Mình đang thử nghiệm app MemoCap, giúp sắp xếp ảnh chụp màn hình. Bạn bấm link này bằng tài khoản Google đã gửi mình, chọn "Become a tester", cài app rồi dùng vài phút mỗi ngày trong ít nhất 14 ngày, đừng rời chương trình nhé: [LINK]. Gặp lỗi hay có góp ý thì nhắn mình. Cảm ơn bạn!
