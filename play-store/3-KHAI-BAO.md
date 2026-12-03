# Câu trả lời cho Policy > App content

Soạn từ mã nguồn và tài liệu công khai của Firebase, ML Kit. Bạn là người chịu trách nhiệm cuối cùng, hãy đọc qua trước khi gửi.

| Mục | Trả lời |
|---|---|
| Privacy policy | https://cdanh0301.github.io/Memocap_Terms/index.html |
| Ads | No |
| App access | All functionality available without special access (không có đăng nhập) |
| Target audience | **18 and over** duy nhất. Điều khoản Gemini API cấm app hướng đến hoặc dễ được người dưới 18 dùng. |
| News / Government / Financial features / Health | No / No / none / none |
| Advertising ID | No (manifest không có quyền AD_ID) |
| AI-generated content | Không có chat hay tạo ảnh; chỉ tóm tắt và phân loại |

## Photo and video permissions (READ_MEDIA_IMAGES)
Chọn: **core functionality, broad/persistent access**. Dán:

> MemoCap is a screenshot manager. Its core purpose is to automatically detect, index (on-device OCR), categorize, search and clean up all screenshots in the user's library, including ones taken while the app is in the background. Photo Picker only returns items chosen one by one: it cannot detect new screenshots, build the search index or find old ones to clean up, so persistent broad access is needed. Users who decline can still add images through Photo Picker. Image files are not uploaded.

Tên đầy đủ của mục và lựa chọn có thể hơi khác trong Console. Nếu được hỏi quyền đã thu hẹp chưa: chỉ xin ảnh, không xin video.

## Foreground service
Không còn khai báo: quyền `FOREGROUND_SERVICE_DATA_SYNC` đã được bỏ. MANAGE_MEDIA không nằm trong danh sách phải khai báo mà tôi biết; nếu Console hỏi: "Optional. Lets vaulted originals be removed without a prompt each time."

## Content rating (IARC)
Category: Utility / Productivity. Bạo lực, tình dục, ngôn từ, chất cấm, cờ bạc: No. Người dùng tương tác hoặc chia sẻ nội dung với nhau: No. Chia sẻ vị trí: No. Mua hàng số: No.

## Data safety
Collects or shares data: **Yes**. Encrypted in transit: **Yes**. Account creation: none. Deletion request: có qua email trong chính sách.

| Loại dữ liệu | Collected | Shared | Bắt buộc? | Mục đích |
|---|---|---|---|---|
| Photos | No (tệp ảnh không rời máy) | No | | |
| App activity > Other user-generated content (văn bản OCR, tiêu đề, nhãn, tên danh mục) | Yes | **Yes** | Optional | App functionality |
| App activity > In-app search history (từ khóa gửi AI) | Yes | **Yes** | Optional | App functionality |
| App activity > App interactions (ML Kit, phiên dùng Firebase) | Yes | No | Required | Analytics |
| App info and performance > Crash logs | Yes | No | Required | Analytics |
| App info and performance > Diagnostics | Yes | No | Required | Analytics |
| Device or other IDs (mã bản cài đặt Firebase, ML Kit) | Yes | No | Required | Analytics, Fraud prevention and security |

Không chọn "processed ephemerally" cho các dòng trên.

Chọn **Shared: Yes** vì gói Gemini miễn phí cho Google dùng nội dung cho mục đích riêng. Với mục đích chia sẻ, chọn App functionality. Khi chuyển sang gói trả phí có thể đổi lại thành No và sửa chính sách, hộp thoại trong app.

OCR có thể chứa địa chỉ, tên hay tin nhắn còn sót sau lọc. Nếu muốn chặt hơn, khai thêm Personal info > Name, Address, Other info: Collected, Shared, Optional, App functionality.
