package com.naaammme.bbspace.feature.im.navigation

import android.net.Uri
import androidx.compose.runtime.remember
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.naaammme.bbspace.core.model.ImSessionItem
import com.naaammme.bbspace.feature.im.conversation.ImConversationArgs
import com.naaammme.bbspace.feature.im.conversation.ImConversationScreen
import com.naaammme.bbspace.feature.im.conversation.toConversationArgs
import com.naaammme.bbspace.feature.im.feed.MsgFeedScreen

const val IM_ROUTE = "im"

private const val TALKER_ID_ARG = "talkerId"
private const val SESSION_TYPE_ARG = "sessionType"
private const val TITLE_ARG = "title"
private const val AVATAR_ARG = "avatar"
private const val IM_CONVERSATION_ROUTE =
    "im/conversation/{$TALKER_ID_ARG}/{$SESSION_TYPE_ARG}?$TITLE_ARG={$TITLE_ARG}&$AVATAR_ARG={$AVATAR_ARG}"

const val IM_MSG_FEED_ROUTE = "im/msg_feed"

fun NavController.navigateToImConversation(
    item: ImSessionItem
) {
    val args = item.toConversationArgs() ?: return
    navigate(
        "im/conversation/${args.talkerId}/${args.sessionType}" +
            "?title=${Uri.encode(args.title)}&avatar=${Uri.encode(args.avatar.orEmpty())}"
    )
}

fun NavGraphBuilder.imConversationScreen(
    onBack: () -> Unit
) {
    composable(
        route = IM_CONVERSATION_ROUTE,
        arguments = listOf(
            navArgument(TALKER_ID_ARG) { type = NavType.LongType },
            navArgument(SESSION_TYPE_ARG) { type = NavType.IntType },
            navArgument(TITLE_ARG) {
                type = NavType.StringType
                defaultValue = ""
            },
            navArgument(AVATAR_ARG) {
                type = NavType.StringType
                defaultValue = ""
            }
        )
    ) { backStackEntry ->
        val args = remember(backStackEntry) {
            val arguments = backStackEntry.arguments
            ImConversationArgs(
                talkerId = arguments?.getLong(TALKER_ID_ARG) ?: 0L,
                sessionType = arguments?.getInt(SESSION_TYPE_ARG) ?: 0,
                title = arguments?.getString(TITLE_ARG).orEmpty(),
                avatar = arguments?.getString(AVATAR_ARG)?.takeIf(String::isNotBlank)
            )
        }
        ImConversationScreen(
            args = args,
            onBack = onBack
        )
    }
}

fun NavController.navigateToMsgFeed() {
    navigate(IM_MSG_FEED_ROUTE)
}

fun NavGraphBuilder.imMsgFeedScreen(
    onBack: () -> Unit
) {
    composable(route = IM_MSG_FEED_ROUTE) {
        MsgFeedScreen(
            onBack = onBack
        )
    }
}
