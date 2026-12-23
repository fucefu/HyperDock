package io.github.z1812.hyperdock

import io.github.z1812.hyperdock.PrefKeys
import io.github.z1812.hyperdock.editentry.EditEntry

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import io.github.z1812.hyperdock.compose.data.PrefsRepository
import io.github.z1812.hyperdock.compose.navigation.HyperDockAppRoot
import io.github.z1812.hyperdock.compose.theme.HyperDockTheme
import io.github.z1812.hyperdock.xposed.LogUtil as Log

/** Android/Compose 应用入口。 */
class MainActivity : ComponentActivity() {

    /** 侧栏编辑态的＋入口通过 Intent extra 指定要直接打开的页面。 */
    private val routeState = mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        routeState.value = intent.getStringExtra(EditEntry.EXTRA_ROUTE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        routeState.value = intent?.getStringExtra(EditEntry.EXTRA_ROUTE)
        Log.i(TAG, "onCreate ver=${BuildConfig.BUILD_TIME} dark=${resources.configuration.uiMode}")
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION,
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        val systemInDarkTheme =
            resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
        val prefs = PrefsRepository(this)
        val useDarkSystemBars = when (prefs.getString(PrefKeys.THEME_MODE, "system")) {
            "light" -> false
            "dark" -> true
            else -> systemInDarkTheme
        }
        val systemBarStyle = if (useDarkSystemBars) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(
            statusBarStyle = systemBarStyle,
            navigationBarStyle = systemBarStyle,
        )
        setContent {
            val context = LocalContext.current
            val repository = remember { PrefsRepository(context) }
            HyperDockTheme(repository) {
                HyperDockAppRoot(
                    prefs = repository,
                    initialRoute = routeState.value,
                    onRouteHandled = { routeState.value = null },
                )
            }
        }
        Log.i(TAG, "content set")
    }

    override fun onResume() {
        super.onResume()
        Log.i(TAG, "onResume")
    }

    override fun onPause() {
        Log.i(TAG, "onPause")
        super.onPause()
    }
}

private const val TAG = "Activity"
