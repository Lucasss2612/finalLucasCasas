package ar.edu.dai.robotmonitor

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import ar.edu.dai.robotmonitor.ui.RobotRoute
import ar.edu.dai.robotmonitor.ui.RobotViewModel

class MainActivity : ComponentActivity() {
    // El ViewModel sobrevive a la rotación; la Activity solo conecta la UI con él.
    private val viewModel: RobotViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF174C72))) {
                RobotRoute(viewModel)
            }
        }
    }
}
