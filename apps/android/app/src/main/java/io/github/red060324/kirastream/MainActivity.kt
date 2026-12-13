package io.github.red060324.kirastream

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.red060324.kirastream.ui.navigation.KiraNavGraph
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val appContainer = (application as KiraStreamApp).container
        setContent {
            KiraStreamTheme {
                KiraNavGraph(
                    catalogRepository = appContainer.catalogRepository,
                    danmakuRepository = appContainer.danmakuRepository,
                    syncRepository = appContainer.syncRepository,
                    aiRepository = appContainer.aiRepository,
                )
            }
        }
    }
}
