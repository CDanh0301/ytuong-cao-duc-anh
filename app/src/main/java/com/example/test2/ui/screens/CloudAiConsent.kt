package com.example.test2.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.test2.ui.theme.AppColors

/**
 * Prominent disclosure required by Google Play's User Data policy. Nothing is sent to Cloud AI
 * until the user taps "Đồng ý". Declining keeps every on-device feature working.
 */
@Composable
fun CloudAiConsentDialog(
    privacyPolicyUrl: String,
    onOpenPolicy: () -> Unit,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = AppColors.SurfaceAlabaster,
            shadowElevation = 16.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp)
            ) {
                Text(
                    text = "Dùng AI trên máy chủ để phân loại ảnh?",
                    fontFamily = FontFamily.Serif,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AppColors.ForestTeal
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Nếu bạn đồng ý, MemoCap sẽ thu thập và gửi văn bản nhận dạng được trong ảnh chụp màn hình, tên tệp ảnh, nhãn nội dung ảnh, tên danh mục và từ khóa tìm kiếm của bạn đến máy chủ của MemoCap và Google Gemini để phân loại, tóm tắt và tìm kiếm ảnh. Việc này diễn ra cả khi ứng dụng đang đóng hoặc không được sử dụng.",
                    fontSize = 14.sp,
                    color = AppColors.DeepPineText,
                    lineHeight = 20.sp
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Ảnh gốc không được gửi đi. Trước khi gửi, ứng dụng tự động che các dữ liệu nhận ra được như số thẻ, số tài khoản, số điện thoại, email, giấy tờ tùy thân và mã OTP. Bộ lọc này có thể bỏ sót.",
                    fontSize = 13.sp,
                    color = AppColors.WarmTaupeText,
                    lineHeight = 19.sp
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "MemoCap đang dùng gói miễn phí của Gemini. Google có thể dùng văn bản được gửi để cải thiện sản phẩm và công nghệ AI của Google, và người đánh giá của Google có thể đọc văn bản đó. Nếu ảnh của bạn thường chứa thông tin riêng tư hoặc bí mật, hãy chọn không đồng ý.",
                    fontSize = 14.sp,
                    color = AppColors.DeepPineText,
                    lineHeight = 20.sp
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Nếu không đồng ý, ảnh vẫn được phân tích ngay trên máy. Bạn có thể đổi lựa chọn trong Cài đặt.",
                    fontSize = 13.sp,
                    color = AppColors.WarmTaupeText,
                    lineHeight = 19.sp
                )
                if (privacyPolicyUrl.isNotBlank()) {
                    TextButton(onClick = onOpenPolicy) {
                        Text("Chính sách quyền riêng tư", color = AppColors.ForestTeal, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onAccept,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AppColors.ForestTeal,
                            contentColor = AppColors.SurfaceAlabaster
                        )
                    ) { Text("Đồng ý", fontWeight = FontWeight.Bold) }
                    OutlinedButton(
                        onClick = onDecline,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = AppColors.WarmTaupeText)
                    ) { Text("Không, chỉ xử lý trên máy") }
                }
            }
        }
    }
}

@Composable
fun CloudAiSettingsCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    privacyPolicyUrl: String,
    onOpenPolicy: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AppColors.SurfaceAlabaster),
        border = BorderStroke(1.dp, AppColors.BorderSand),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "AI trên máy chủ",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = AppColors.DeepPineText
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (enabled) {
                            "Văn bản trong ảnh (đã che dữ liệu nhạy cảm nhận ra được) được gửi đến Google Gemini để phân loại"
                        } else {
                            "Đang tắt: ảnh chỉ được phân tích trên máy"
                        },
                        fontSize = 12.sp,
                        color = AppColors.WarmTaupeText,
                        lineHeight = 16.sp
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = AppColors.SurfaceAlabaster,
                        checkedTrackColor = AppColors.ForestTeal,
                        uncheckedThumbColor = AppColors.SurfaceAlabaster,
                        uncheckedTrackColor = AppColors.WarmSand,
                        uncheckedBorderColor = AppColors.BorderSand
                    )
                )
            }
            if (privacyPolicyUrl.isNotBlank()) {
                TextButton(onClick = onOpenPolicy) {
                    Text("Chính sách quyền riêng tư", color = AppColors.ForestTeal, fontSize = 13.sp)
                }
            }
        }
    }
}
