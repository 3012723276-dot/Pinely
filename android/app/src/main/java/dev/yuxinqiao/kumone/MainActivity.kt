package dev.yuxinqiao.kumone

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.yuxinqiao.kumone.data.AppSettings
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.ui.I18n
import dev.yuxinqiao.kumone.ui.PinelyApp
import dev.yuxinqiao.kumone.ui.PinelyTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 横屏规则照 iOS (PinelyApp 按当前页动态切)：锁竖屏页
        // PORTRAIT、放行页 SENSOR (竖+左右横)。这里只是首帧
        // 默认，PinelyApp 组合后立刻按当前页覆盖。
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        enableEdgeToEdge()
        // 播放状态栏（媒体通知）需要通知权限；只声明不请求的话
        // Android 13+ 上通知永远不显示。
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
        RunLog.init(applicationContext)
        RunLog.info("app", "Pinely 启动")
        // One AppSettings instance drives theme + every settings switch.
        // Sync the in-app language before the first frame so a persisted
        // non-system language does not flash the system language first.
        val settings = AppSettings(applicationContext)
        I18n.sync(settings)
        setContent {
            PinelyTheme(
                appearance = settings.appearance,
                uiScale = settings.uiScale,
                customBackgroundPath = settings.customBackgroundPath,
            ) {
                PinelyApp(settings = settings)
            }
        }
    }
}
