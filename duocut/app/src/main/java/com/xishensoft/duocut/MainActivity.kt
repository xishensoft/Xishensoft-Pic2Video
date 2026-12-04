package com.xishensoft.duocut

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.xishensoft.duocut.ui.DuoCutApp
import com.xishensoft.duocut.ui.DuoCutTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val profile = DeviceProfiles.bundledName(assets)
        setContent {
            DuoCutTheme {
                DuoCutApp(
                    versionName = BuildConfig.VERSION_NAME,
                    deviceProfile = profile,
                )
            }
        }
    }
}
