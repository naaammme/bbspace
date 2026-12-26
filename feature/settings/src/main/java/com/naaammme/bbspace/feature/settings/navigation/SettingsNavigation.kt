package com.naaammme.bbspace.feature.settings.navigation

import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.compose.runtime.Composable
import com.naaammme.bbspace.core.settings.AppearancePrefs
import com.naaammme.bbspace.core.settings.FeedPrefs
import com.naaammme.bbspace.core.settings.PlaybackPrefs
import com.naaammme.bbspace.core.settings.SystemPrefs
import com.naaammme.bbspace.feature.settings.SettingsScreen
import com.naaammme.bbspace.feature.settings.about.AboutScreen
import com.naaammme.bbspace.feature.settings.appearance.AppearanceSettingsScreen
import com.naaammme.bbspace.feature.settings.audioVideo.AudioVideoSettingsScreen
import com.naaammme.bbspace.feature.settings.errorlog.ErrorLogScreen
import com.naaammme.bbspace.feature.settings.feed.FeedSettingsScreen
import com.naaammme.bbspace.feature.settings.other.OtherSettingsScreen
import com.naaammme.bbspace.feature.settings.performance.PerformanceSettingsScreen
import com.naaammme.bbspace.feature.settings.privacy.PrivacySettingsScreen
import javax.inject.Inject

const val SETTINGS_ROUTE = "settings"
const val APPEARANCE_ROUTE = "settings/appearance"
const val PERFORMANCE_ROUTE = "settings/performance"
const val PRIVACY_ROUTE = "settings/privacy"
const val FEED_SETTINGS_ROUTE = "settings/feed"
const val AUDIO_VIDEO_ROUTE = "settings/audio_video"
const val OTHER_SETTINGS_ROUTE = "settings/other"
const val ERROR_LOG_ROUTE = "settings/error_log"
const val ABOUT_ROUTE = "settings/about"
const val HOME_INTEREST_ROUTE = "home/interest"

class SettingsNavigation @Inject constructor(
    private val appearancePrefs: AppearancePrefs,
    private val feedPrefs: FeedPrefs,
    private val playbackPrefs: PlaybackPrefs,
    private val systemPrefs: SystemPrefs
) {
    fun register(graph: NavGraphBuilder, navController: NavHostController) = with(graph) {
        composable(SETTINGS_ROUTE) {
            SettingsScreen(
                onBack = { navController.popBackStack() },
                onNavigateToRoute = { navController.navigate(it) },
                detailContent = { route, onBack ->
                    SettingsDetailScreen(route, onBack, navController)
                }
            )
        }

        composable(APPEARANCE_ROUTE) {
            SettingsDetailScreen(APPEARANCE_ROUTE, { navController.popBackStack() }, navController)
        }

        composable(PERFORMANCE_ROUTE) {
            SettingsDetailScreen(PERFORMANCE_ROUTE, { navController.popBackStack() }, navController)
        }

        composable(AUDIO_VIDEO_ROUTE) {
            SettingsDetailScreen(AUDIO_VIDEO_ROUTE, { navController.popBackStack() }, navController)
        }

        composable(PRIVACY_ROUTE) {
            SettingsDetailScreen(PRIVACY_ROUTE, { navController.popBackStack() }, navController)
        }

        composable(FEED_SETTINGS_ROUTE) {
            SettingsDetailScreen(FEED_SETTINGS_ROUTE, { navController.popBackStack() }, navController)
        }

        composable(OTHER_SETTINGS_ROUTE) {
            SettingsDetailScreen(OTHER_SETTINGS_ROUTE, { navController.popBackStack() }, navController)
        }

        composable(ERROR_LOG_ROUTE) {
            SettingsDetailScreen(ERROR_LOG_ROUTE, { navController.popBackStack() }, navController)
        }

        composable(ABOUT_ROUTE) {
            SettingsDetailScreen(ABOUT_ROUTE, { navController.popBackStack() }, navController)
        }
    }

    @Composable
    private fun SettingsDetailScreen(
        route: String,
        onBack: () -> Unit,
        navController: NavHostController
    ) {
        when (route) {
            APPEARANCE_ROUTE -> AppearanceSettingsScreen(onBack, appearancePrefs)
            PERFORMANCE_ROUTE -> PerformanceSettingsScreen(
                onBack = onBack,
                useSystemDns = systemPrefs.useSystemDns,
                preferredFrameRate = appearancePrefs.preferredFrameRate
            )
            AUDIO_VIDEO_ROUTE -> AudioVideoSettingsScreen(onBack, playbackPrefs)
            PRIVACY_ROUTE -> PrivacySettingsScreen(onBack)
            FEED_SETTINGS_ROUTE -> FeedSettingsScreen(
                onBack = onBack,
                onNavigateToInterest = { navController.navigate(HOME_INTEREST_ROUTE) },
                prefs = feedPrefs
            )
            OTHER_SETTINGS_ROUTE -> OtherSettingsScreen(
                onBack = onBack,
                searchSuggestion = systemPrefs.searchSuggestion,
                reportLiveEntry = playbackPrefs.reportLiveEntry
            )
            ERROR_LOG_ROUTE -> ErrorLogScreen(onBack)
            ABOUT_ROUTE -> {
                val context = LocalContext.current
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                @Suppress("DEPRECATION")
                val versionCode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    info.longVersionCode
                } else {
                    info.versionCode.toLong()
                }
                AboutScreen(
                    onBack = onBack,
                    versionName = info.versionName ?: "unknown",
                    versionCode = versionCode
                )
            }
            else -> Unit
        }
    }
}
