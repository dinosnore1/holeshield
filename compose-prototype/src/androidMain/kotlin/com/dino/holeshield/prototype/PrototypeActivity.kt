package com.dino.holeshield.prototype

import android.app.UiModeManager
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf

class PrototypeActivity : ComponentActivity() {
    private val visible = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tv = getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        setContent {
            QueryLog(
                initialServer = "",
                television = tv,
                active = visible.value,
                now = System::currentTimeMillis,
                timeLabel = ::timeLabel,
                connect = ::connectDashboard,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        visible.value = true
    }

    override fun onStop() {
        visible.value = false
        super.onStop()
    }
}
