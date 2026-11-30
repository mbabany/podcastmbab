package com.podcastmbab

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.podcastmbab.ui.PodcastMbabRoot
import kotlinx.coroutines.launch
import com.podcastmbab.ui.theme.PodcastMbabTheme

class MainActivity : ComponentActivity() {
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as PodcastMbabApp).container
        container.player.connect()
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            PodcastMbabTheme {
                PodcastMbabRoot(container)
            }
        }
    }

    /** App visible : Android accepte le service d'analyse au premier plan, qui continuera hors de l'app. */
    override fun onStart() {
        super.onStart()
        val container = (application as PodcastMbabApp).container
        container.appScope.launch {
            if (container.analysisQueue.hasPending()) container.downloads.kickAnalysisQueue()
        }
    }
}
