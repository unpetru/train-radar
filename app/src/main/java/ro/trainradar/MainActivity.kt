package ro.trainradar

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.trainradar.ui.AppTheme
import ro.trainradar.ui.TrainRadarScreen

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by vm.state.collectAsStateWithLifecycle()
            // Keep the screen on while following a train.
            LaunchedEffect(state.tracking) {
                if (state.tracking) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            AppTheme {
                TrainRadarScreen(state, vm)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The user may have changed permissions or battery settings and come back.
        vm.refreshSystemStatus()
    }
}
