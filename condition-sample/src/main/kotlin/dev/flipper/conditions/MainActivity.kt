package dev.flipper.conditions

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.flipper.api.Flipper
import dev.flipper.conditions.featuretest.FeatureTestScreen
import dev.flipper.ui.FlipperScreen

/** One application-scoped session, including while a file transfer outlives the activity. */
class ConditionsApp : Application() {
    val flipper by lazy { Flipper.create(this) }
}

class MainActivity : ComponentActivity() {
    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val client = (application as ConditionsApp).flipper
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding()) {
                        var tab by rememberSaveable { mutableIntStateOf(0) }
                        PrimaryTabRow(selectedTabIndex = tab) {
                            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Flipper") })
                            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Conditions") })
                        }
                        if (tab == 0) {
                            FlipperScreen(client)
                        } else {
                            BackHandler { tab = 0 }
                            FeatureTestScreen(client)
                        }
                    }
                }
            }
        }
    }
}
