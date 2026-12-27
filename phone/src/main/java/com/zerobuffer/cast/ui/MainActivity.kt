package com.zerobuffer.cast.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.zerobuffer.cast.graph
import com.zerobuffer.cast.protocol.ControlAction
import com.zerobuffer.cast.server.StreamService
import com.zerobuffer.cast.tv.CastTarget
import kotlinx.coroutines.launch

/** AppCompatActivity (not ComponentActivity) because the Cast MediaRouteButton needs a FragmentActivity. */
class MainActivity : AppCompatActivity() {
    private val viewModel: MainViewModel by viewModels()

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        StreamService.start(this)
        askForNotifications()
        if (savedInstanceState == null) viewModel.handleIntent(intent)

        setContent {
            ZeroBufferTheme {
                Shell(viewModel)
            }
        }

        lifecycleScope.launch {
            graph.quitRequests.collect { finishAndRemoveTask() }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.discovery.start()
                graph.companion.reconnectNow()
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    graph.discovery.stop()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.handleIntent(intent)
    }

    /** Phone volume keys control the TV while casting to the ZeroBuffer TV app. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val router = graph.router
        if (router.target.value == CastTarget.COMPANION &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                router.control(if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) ControlAction.VOLUME_UP else ControlAction.VOLUME_DOWN)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
