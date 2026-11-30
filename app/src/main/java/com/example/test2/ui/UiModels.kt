package com.example.test2.ui

import com.example.test2.shared.models.Category
import com.example.test2.shared.models.Photo

data class RetroactiveCategoryPrompt(
    val category: Category,
    val matchingPhotoIds: List<String>,
    val previewPhotos: List<Photo> = emptyList()
)

data class RestoreProgress(
    val current: Int = 0,
    val total: Int = 0
) {
    val first: Int get() = current
    val second: Int get() = total
}
