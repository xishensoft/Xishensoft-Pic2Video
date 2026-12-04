package com.xishensoft.duocut.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 骨架版的入口界面：只显示版本与内置设备档案。
 * 上屏预览、下屏时间轴、双屏容器在 M1 里实现（见 docs/duocut/首版功能范围.md）。
 */
@Composable
fun DuoCutApp(versionName: String, deviceProfile: String) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = "DuoCut", style = MaterialTheme.typography.headlineLarge)
            Text(text = "版本 $versionName（工程骨架）", style = MaterialTheme.typography.bodyLarge)
            Text(text = "内置设备档案：$deviceProfile", style = MaterialTheme.typography.bodyMedium)
            Text(
                text = "下一步：M1 单轨闭环——素材、下屏时间轴、上屏预览、1080p30 导出。",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
