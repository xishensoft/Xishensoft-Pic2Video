package com.xishensoft.duocut

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * 内置设备档案的入口。档案格式见 docs/duocut/设备配置文件.md，
 * 加载顺序（内置 -> 用户目录覆盖 -> 运行时真值）还没实现，这里先证明 assets 打进了 APK。
 */
object DeviceProfiles {
    const val DEFAULT_ASSET: String = "devices/retroid-pocket-duo.json"

    fun bundledName(assets: AssetManager): String = runCatching {
        val text = assets.open(DEFAULT_ASSET).bufferedReader().use { it.readText() }
        val profile = JSONObject(text)
        val name = profile.optString("name", "未命名档案")
        val screens = profile.optJSONArray("screens")?.length() ?: 0
        "$name（$screens 块屏）"
    }.getOrElse { "内置档案读取失败：${it.message}" }
}
