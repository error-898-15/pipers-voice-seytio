package com.pipers.seytio

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import com.pipers.seytio.data.GalleryRepository
import com.pipers.seytio.data.GalleryVideoItem
import com.pipers.seytio.data.SeytioVoiceManager
import com.pipers.seytio.ui.screens.GalleryScreen
import com.pipers.seytio.ui.screens.PlayerScreen
import com.pipers.seytio.ui.screens.VoicePackScreen
import com.pipers.seytio.ui.theme.LiquidGlassTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val galleryRepo = GalleryRepository(applicationContext)
        val voiceManager = SeytioVoiceManager(applicationContext)

        setContent {
            LiquidGlassTheme {
                var videos by remember { mutableStateOf<List<GalleryVideoItem>>(emptyList()) }
                var selectedVideo by remember { mutableStateOf<GalleryVideoItem?>(null) }
                var showVoicePack by remember { mutableStateOf(false) }
                var refreshKey by remember { mutableIntStateOf(0) }

                val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Manifest.permission.READ_MEDIA_VIDEO
                } else {
                    Manifest.permission.READ_EXTERNAL_STORAGE
                }

                val permLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    if (granted) refreshKey++
                }

                LaunchedEffect(Unit) {
                    permLauncher.launch(permission)
                }

                LaunchedEffect(refreshKey) {
                    videos = runCatching { galleryRepo.loadDeviceVideos() }.getOrDefault(emptyList())
                }

                when {
                    selectedVideo != null -> PlayerScreen(
                        video = selectedVideo!!,
                        voiceManager = voiceManager,
                        onBack = {
                            selectedVideo = null
                            refreshKey++
                        }
                    )
                    showVoicePack -> VoicePackScreen(
                        voiceManager = voiceManager,
                        onBack = { showVoicePack = false }
                    )
                    else -> GalleryScreen(
                        videos = videos,
                        voicePackInstalled = voiceManager.isInstalledOffline(),
                        onVideoClick = { selectedVideo = it },
                        onOpenVoicePack = { showVoicePack = true }
                    )
                }
            }
        }
    }
}
