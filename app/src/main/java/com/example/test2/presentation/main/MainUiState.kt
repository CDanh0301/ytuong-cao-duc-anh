package com.example.test2.presentation.main

import com.example.test2.ui.AppTab

data class MainUiState(
    val activeTab: AppTab = AppTab.PHOTOS,
    val hasStoragePermission: Boolean = false,
    val isScanning: Boolean = false,
    val pendingAiCount: Int = 0
)
