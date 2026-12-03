package com.example.test2.ui.screens

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.example.test2.ui.theme.AppColors

/** In-app disclosure shown immediately before the system photo/notification permission request. */
@Composable
fun PhotoAccessRationaleDialog(
    mentionNotifications: Boolean,
    onContinue: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppColors.SurfaceAlabaster,
        title = { Text("Cho phép truy cập ảnh", fontWeight = FontWeight.Bold, color = AppColors.DeepPineText) },
        text = {
            Text(
                buildString {
                    append("MemoCap đọc ảnh trên thiết bị để tìm ảnh chụp màn hình, nhận dạng chữ, phân loại, tìm kiếm và dọn ảnh cũ. ")
                    append("Việc này diễn ra cả khi ứng dụng đang đóng hoặc không được sử dụng. Tệp ảnh không được gửi lên máy chủ.\n\n")
                    append("Bạn có thể cho phép tất cả ảnh hoặc chỉ một số ảnh. Nếu không cho phép, bạn vẫn có thể tự thêm từng ảnh.")
                    if (mentionNotifications) {
                        append("\n\nMemoCap cũng xin quyền gửi thông báo để báo sự kiện tìm thấy trong ảnh và nhắc dọn ảnh cũ.")
                    }
                },
                color = AppColors.WarmTaupeText,
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        },
        confirmButton = {
            Button(
                onClick = onContinue,
                colors = ButtonDefaults.buttonColors(containerColor = AppColors.ForestTeal)
            ) { Text("Tiếp tục") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Để sau", color = AppColors.WarmTaupeText) }
        }
    )
}

/** Shown when Android no longer displays the permission dialog, so only Settings can grant access. */
@Composable
fun PhotoAccessSettingsDialog(onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppColors.SurfaceAlabaster,
        title = { Text("Bật quyền ảnh trong Cài đặt", fontWeight = FontWeight.Bold, color = AppColors.DeepPineText) },
        text = {
            Text(
                "MemoCap chưa được truy cập ảnh. Hãy mở Cài đặt, chọn Quyền, rồi chọn Ảnh và video để cho phép.",
                color = AppColors.WarmTaupeText
            )
        },
        confirmButton = {
            Button(
                onClick = onOpenSettings,
                colors = ButtonDefaults.buttonColors(containerColor = AppColors.ForestTeal)
            ) { Text("Mở Cài đặt") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Để sau", color = AppColors.WarmTaupeText) }
        }
    )
}
