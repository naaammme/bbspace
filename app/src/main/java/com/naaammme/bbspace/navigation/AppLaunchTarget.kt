package com.naaammme.bbspace.navigation

import android.content.Intent
import androidx.compose.runtime.Immutable
import com.naaammme.bbspace.core.model.LiveRoute
import com.naaammme.bbspace.core.model.SpaceRoute
import com.naaammme.bbspace.core.model.VideoTarget
import com.naaammme.bbspace.core.navigation.WebLinkParser
import com.naaammme.bbspace.core.navigation.WebLinkTarget
import com.naaammme.bbspace.feature.download.navigation.DOWNLOAD_ROUTE
import com.naaammme.bbspace.feature.history.navigation.HISTORY_ROUTE
import com.naaammme.bbspace.feature.search.navigation.SEARCH_ROUTE

@Immutable
sealed interface AppLaunchTarget {
    data class Video(val target: VideoTarget) : AppLaunchTarget
    data class Space(val route: SpaceRoute) : AppLaunchTarget
    data class Live(val route: LiveRoute) : AppLaunchTarget
    data class Route(val route: String) : AppLaunchTarget
}

fun Intent?.toAppLaunchTarget(): AppLaunchTarget? {
    if (this == null) return null
    val shortcutRoute = when (action) {
        "com.naaammme.bbspace.action.SHORTCUT_DOWNLOAD" -> DOWNLOAD_ROUTE
        "com.naaammme.bbspace.action.SHORTCUT_SEARCH" -> SEARCH_ROUTE
        "com.naaammme.bbspace.action.SHORTCUT_HISTORY" -> HISTORY_ROUTE
        else -> null
    }
    if (shortcutRoute != null) return AppLaunchTarget.Route(shortcutRoute)

    val url = dataString ?: return null
    return when (val target = WebLinkParser.parse(url)) {
        is WebLinkTarget.ToVideo -> AppLaunchTarget.Video(target.target)
        is WebLinkTarget.ToSpace -> AppLaunchTarget.Space(SpaceRoute(mid = target.mid))
        is WebLinkTarget.ToLive -> AppLaunchTarget.Live(LiveRoute(roomId = target.roomId))
        WebLinkTarget.External,
        WebLinkTarget.Stay -> null
    }
}
