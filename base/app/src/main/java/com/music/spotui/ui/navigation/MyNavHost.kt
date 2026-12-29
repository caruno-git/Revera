package com.music.spotui.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.navArgument
import com.music.spotui.radio.ui.ImmersiveLiveRadioScreen
import com.music.spotui.radio.ui.LiveRadioScreen
import com.music.spotui.ui.components.ArtistChooserHost
import com.music.spotui.ui.immersive.motion.ImmersiveMotion.Pages as IPages
import com.music.spotui.ui.immersive.pages.ImmersiveDownloadsScreen
import com.music.spotui.ui.immersive.pages.ImmersiveEpisodeScreen
import com.music.spotui.ui.immersive.pages.ImmersiveEpisodesScreen
import com.music.spotui.ui.immersive.pages.ImmersiveEqualizerScreen
import com.music.spotui.ui.immersive.pages.ImmersiveExtensionEntryScreen
import com.music.spotui.ui.immersive.pages.ImmersiveExtensionScreen
import com.music.spotui.ui.immersive.pages.ImmersiveExtensionsScreen
import com.music.spotui.ui.immersive.pages.ImmersiveFolderScreen
import com.music.spotui.ui.immersive.pages.ImmersiveFriendsScreen
import com.music.spotui.ui.immersive.pages.ImmersiveHiddenSongsScreen
import com.music.spotui.ui.immersive.pages.ImmersiveLocalFilesScreen
import com.music.spotui.ui.immersive.pages.ImmersiveLocalPlaylistScreen
import com.music.spotui.ui.immersive.pages.ImmersiveNewEpisodesScreen
import com.music.spotui.ui.immersive.pages.ImmersiveNewReleasesScreen
import com.music.spotui.ui.immersive.pages.ImmersiveQueueScreen
import com.music.spotui.ui.immersive.pages.ImmersiveRecapScreen
import com.music.spotui.ui.immersive.pages.ImmersiveRecentlyPlayedScreen
import com.music.spotui.ui.immersive.pages.ImmersiveSettingsScreen
import com.music.spotui.ui.immersive.pages.ImmersiveWhatsNewScreen
import com.music.spotui.ui.immersive.people.ImmersiveFollowListScreen
import com.music.spotui.ui.immersive.people.ImmersiveProfileScreen
import com.music.spotui.ui.immersive.podcast.ImmersiveShowScreen
import com.music.spotui.ui.immersive.screens.ImmersiveAlbumByIdScreen
import com.music.spotui.ui.immersive.screens.ImmersiveArtistReleasesScreen
import com.music.spotui.ui.immersive.screens.ImmersiveArtistScreen
import com.music.spotui.ui.immersive.screens.ImmersiveCategoryScreen
import com.music.spotui.ui.immersive.screens.ImmersiveContextScreen
import com.music.spotui.ui.immersive.screens.ImmersiveHomeScreen
import com.music.spotui.ui.immersive.screens.ImmersiveLibraryScreen
import com.music.spotui.ui.immersive.screens.ImmersiveSearchScreen
import com.music.spotui.ui.immersive.screens.YtmBrowseScreen
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.screens.AlbumByIdScreen
import com.music.spotui.ui.screens.ArtistReleasesScreen
import com.music.spotui.ui.screens.ArtistScreen
import com.music.spotui.ui.screens.CategoryScreen
import com.music.spotui.ui.screens.ContextScreen
import com.music.spotui.ui.screens.DownloadsScreen
import com.music.spotui.ui.screens.EpisodeScreen
import com.music.spotui.ui.screens.EpisodesScreen
import com.music.spotui.ui.screens.EqualizerScreen
import com.music.spotui.ui.screens.ExtensionEntryScreen
import com.music.spotui.ui.screens.ExtensionPageScreen
import com.music.spotui.ui.screens.ExtensionScreen
import com.music.spotui.ui.screens.ExtensionsScreen
import com.music.spotui.ui.screens.FOLLOW_LIST_ROUTE
import com.music.spotui.ui.screens.FolderScreen
import com.music.spotui.ui.screens.FollowListScreen
import com.music.spotui.ui.screens.FriendActivityScreen
import com.music.spotui.ui.screens.HiddenSongsScreen
import com.music.spotui.ui.screens.HomeScreen
import com.music.spotui.ui.screens.LibraryScreen
import com.music.spotui.ui.screens.LocalAlbumScreen
import com.music.spotui.ui.screens.LocalFilesScreen
import com.music.spotui.ui.screens.LocalPlaylistScreen
import com.music.spotui.ui.screens.NewEpisodesScreen
import com.music.spotui.ui.screens.NewReleasesScreen
import com.music.spotui.ui.screens.ProfileScreen
import com.music.spotui.ui.screens.QueueScreen
import com.music.spotui.ui.screens.RecapScreen
import com.music.spotui.ui.screens.RecentlyPlayedScreen
import com.music.spotui.ui.screens.SearchScreen
import com.music.spotui.ui.screens.SettingsScreen
import com.music.spotui.ui.screens.ShowScreen
import com.music.spotui.ui.screens.WhatsNewScreen

@Composable
fun MyNavHost(
    navHostController: NavHostController,
    modifier: Modifier = Modifier,
) {
    val startDestination = Routes.Home.route
    // The look (Settings > Display) is read through State objects: the graph builder and the
    // transitions keep the same lambdas, so a switch never rebuilds the graph (or the back stack).
    val immersiveState = rememberUpdatedState(isImmersive())
    val reduceState = rememberUpdatedState(rememberReduceMotion())

    ArtistChooserHost()
    NavHost(
        navController = navHostController,
        startDestination = startDestination,
        modifier = modifier,
        // Pages: a short shift with a fade-through, tabs fade in, the player and queue rise
        // from the bottom (see navEnter). The fades put a page in an offscreen layer for
        // their 0.1-0.2 s: the owner's call, a page change read as a hard block without them.
        // The Immersive look pushes pages like a navigation stack (ImmersiveMotion.Pages).
        enterTransition = {
            when {
                immersiveState.value -> IPages.enter(reduceState.value)(this)
                reduceState.value -> EnterTransition.None
                else -> navEnter(initialState, targetState)
            }
        },
        exitTransition = {
            when {
                immersiveState.value -> IPages.exit(reduceState.value)(this)
                reduceState.value -> ExitTransition.None
                else -> navExit(initialState, targetState)
            }
        },
        popEnterTransition = {
            when {
                immersiveState.value -> IPages.popEnter(reduceState.value)(this)
                reduceState.value -> EnterTransition.None
                else -> navPopEnter(initialState, targetState)
            }
        },
        popExitTransition = {
            when {
                immersiveState.value -> IPages.popExit(reduceState.value)(this)
                reduceState.value -> ExitTransition.None
                else -> navPopExit(initialState, targetState)
            }
        },
    ) {
        lookPage(Routes.Home.route, { HomeScreen(navHostController) }, { ImmersiveHomeScreen(navHostController) })

        page(
            "ytmbrowse/{id}?params={params}&title={title}",
            arguments = listOf(
                navArgument("id") { type = NavType.StringType },
                navArgument("params") { type = NavType.StringType; defaultValue = "" },
                navArgument("title") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { entry ->
            YtmBrowseScreen(
                navHostController,
                entry.arguments?.getString("id").orEmpty(),
                entry.arguments?.getString("params"),
                entry.arguments?.getString("title").orEmpty(),
            )
        }

        lookPage(Routes.Search.route, { SearchScreen(navHostController) }, { ImmersiveSearchScreen(navHostController) })
        lookPage(Routes.Library.route, { LibraryScreen(navHostController) }, { ImmersiveLibraryScreen(navHostController) })

        // Older links to the player route open the player sheet over the page instead.
        page(Routes.Player.route) {
            LaunchedEffect(Unit) {
                navHostController.popBackStack(Routes.Player.route, inclusive = true)
                PlayerSheet.show()
            }
        }

        lookPage(Routes.Queue.route, { QueueScreen(navHostController) }, { ImmersiveQueueScreen(navHostController) })
        lookPage(Routes.LocalFiles.route, { LocalFilesScreen(navHostController) }, { ImmersiveLocalFilesScreen(navHostController) })

        page("${Routes.LocalAlbum.route}/{key}") { entry ->
            LocalAlbumScreen(navHostController, entry.arguments?.getString("key").orEmpty(), isImmersive())
        }

        // Live Radio (see com.music.spotui.radio): plays through LocalPlayer, as a Local Files song does.
        lookPage(Routes.LiveRadio.route, { LiveRadioScreen(navHostController) }, { ImmersiveLiveRadioScreen(navHostController) })
        lookPage(Routes.Downloads.route, { DownloadsScreen(navHostController) }, { ImmersiveDownloadsScreen(navHostController) })
        lookPage(Routes.HiddenSongs.route, { HiddenSongsScreen(navHostController) }, { ImmersiveHiddenSongsScreen(navHostController) })
        // The local player's equalizer, speed and silence skipping (Settings > Playback, the player's menu).
        lookPage(Routes.Equalizer.route, { EqualizerScreen(navHostController) }, { ImmersiveEqualizerScreen(navHostController) })
        lookPage(Routes.NewReleases.route, { NewReleasesScreen(navHostController) }, { ImmersiveNewReleasesScreen(navHostController) })
        lookPage(Routes.Episodes.route, { EpisodesScreen(navHostController) }, { ImmersiveEpisodesScreen(navHostController) })
        lookPage(Routes.NewEpisodes.route, { NewEpisodesScreen(navHostController) }, { ImmersiveNewEpisodesScreen(navHostController) })
        lookPage(Routes.Recap.route, { RecapScreen(navHostController) }, { ImmersiveRecapScreen(navHostController) })
        lookPage(Routes.Friends.route, { FriendActivityScreen(navHostController) }, { ImmersiveFriendsScreen(navHostController) })
        // Spotify's own list for the account (every device), not this phone's counter.
        lookPage(Routes.Recent.route, { RecentlyPlayedScreen(navHostController) }, { ImmersiveRecentlyPlayedScreen(navHostController) })
        // New releases and episodes of what the account follows (the bell on Home).
        lookPage(Routes.WhatsNew.route, { WhatsNewScreen(navHostController) }, { ImmersiveWhatsNewScreen(navHostController) })
        lookPage(
            Routes.Liked.route,
            { ContextScreen(navHostController, type = "liked", id = "") },
            { ImmersiveContextScreen(navHostController, type = "liked", id = "") },
        )
        // Settings: sound quality, downloads, data, display, language.
        lookPage(Routes.Settings.route, { SettingsScreen(navHostController) }, { ImmersiveSettingsScreen(navHostController) })
        // Extensions: the Store and Installed tabs; one installed extension's page; a repository's extension before install.
        lookPage(Routes.Extensions.route, { ExtensionsScreen(navHostController) }, { ImmersiveExtensionsScreen(navHostController) })

        page("${Routes.Extension.route}/{id}", arguments = listOf(navArgument("id") { defaultValue = "" })) { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            if (isImmersive()) ImmersiveExtensionScreen(navHostController, id) else ExtensionScreen(navHostController, id)
        }
        page("${Routes.ExtensionEntry.route}/{id}", arguments = listOf(navArgument("id") { defaultValue = "" })) { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            if (isImmersive()) ImmersiveExtensionEntryScreen(navHostController, id) else ExtensionEntryScreen(navHostController, id)
        }
        // An extension's own page (webview.page), sandboxed.
        page("extension-page/{id}", arguments = listOf(navArgument("id") { defaultValue = "" })) { entry ->
            ExtensionPageScreen(navHostController, entry.arguments?.getString("id").orEmpty())
        }

        page(
            "${Routes.Category.route}/{genre}?title={title}",
            arguments = listOf(navArgument("title") { defaultValue = "" }),
        ) { entry ->
            val genre = entry.arguments?.getString("genre").orEmpty()
            val title = entry.arguments?.getString("title").orEmpty().ifBlank { genre }
            if (isImmersive()) ImmersiveCategoryScreen(navHostController, genre = genre, title = title)
            else CategoryScreen(navHostController, genre = genre, title = title)
        }

        page(
            "${Routes.Album.route}/{uString}?artist={artist}&id={albumId}",
            arguments = listOf(
                navArgument("artist") { defaultValue = "" },
                navArgument("albumId") { defaultValue = "" },
            ),
        ) { entry ->
            val uId = entry.arguments?.getString("uString")
            val artist = entry.arguments?.getString("artist").orEmpty()
            val albumId = entry.arguments?.getString("albumId").orEmpty()
            uId?.let { name ->
                if (isImmersive()) ImmersiveAlbumByIdScreen(navHostController, name = name, artist = artist, id = albumId)
                else AlbumByIdScreen(navHostController, name = name, artist = artist, id = albumId)
            }
        }

        page(
            "${Routes.Playlist.route}/{pId}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { entry ->
            entry.arguments?.getString("pId")?.let { id ->
                if (isImmersive()) ImmersiveContextScreen(navHostController, type = "playlist", id = id)
                else ContextScreen(navHostController, type = "playlist", id = id)
            }
        }

        page(
            "${Routes.Profile.route}/{uId}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { entry ->
            val uId = entry.arguments?.getString("uId")
            val name = entry.arguments?.getString("name").orEmpty()
            uId?.let {
                if (isImmersive()) ImmersiveProfileScreen(navHostController, userId = it, userName = name)
                else ProfileScreen(navHostController, userId = it, userName = name)
            }
        }

        page("$LIKED_BY_ARTIST_ROUTE/{key}") { entry ->
            entry.arguments?.getString("key")?.let {
                if (isImmersive()) ImmersiveContextScreen(navHostController, type = "liked-artist", id = it)
                else ContextScreen(navHostController, type = "liked-artist", id = it)
            }
        }

        page("$FOLLOW_LIST_ROUTE/{uId}/{mode}") { entry ->
            val uId = entry.arguments?.getString("uId")
            val followers = entry.arguments?.getString("mode") == "followers"
            uId?.let {
                if (isImmersive()) ImmersiveFollowListScreen(navHostController, userId = it, followers = followers)
                else FollowListScreen(navHostController, userId = it, followers = followers)
            }
        }

        page(
            "${Routes.Show.route}/{sId}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { entry ->
            val sId = entry.arguments?.getString("sId")
            val name = entry.arguments?.getString("name").orEmpty()
            sId?.let {
                if (isImmersive()) ImmersiveShowScreen(navHostController, showId = it, showName = name)
                else ShowScreen(navHostController, showId = it, showName = name)
            }
        }

        page(
            "${Routes.Episode.route}/{eId}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { entry ->
            val eId = entry.arguments?.getString("eId")
            val name = entry.arguments?.getString("name").orEmpty()
            eId?.let {
                if (isImmersive()) ImmersiveEpisodeScreen(navHostController, episodeId = it, fallbackName = name)
                else EpisodeScreen(navHostController, episodeId = it, fallbackName = name)
            }
        }

        page(
            "${Routes.Folder.route}/{uri}?name={name}",
            arguments = listOf(navArgument("name") { defaultValue = "" }),
        ) { entry ->
            val uri = entry.arguments?.getString("uri")
            val name = entry.arguments?.getString("name").orEmpty()
            uri?.let {
                if (isImmersive()) ImmersiveFolderScreen(navHostController, it, name)
                else FolderScreen(navHostController, it, name)
            }
        }

        page("${Routes.LocalPlaylist.route}/{id}") { entry ->
            entry.arguments?.getString("id")?.let {
                if (isImmersive()) ImmersiveLocalPlaylistScreen(navHostController, it)
                else LocalPlaylistScreen(navHostController, it)
            }
        }

        page(
            "${Routes.ArtistReleases.route}/{aString}?id={artistId}",
            arguments = listOf(navArgument("artistId") { defaultValue = "" }),
        ) { entry ->
            val aId = entry.arguments?.getString("aString")
            val artistId = entry.arguments?.getString("artistId").orEmpty()
            aId?.let {
                if (isImmersive()) ImmersiveArtistReleasesScreen(navHostController, it, artistId)
                else ArtistReleasesScreen(navHostController, it, artistId)
            }
        }

        page(
            "${Routes.Artist.route}/{aString}?id={artistId}",
            arguments = listOf(navArgument("artistId") { defaultValue = "" }),
        ) { entry ->
            val aId = entry.arguments?.getString("aString")
            val artistId = entry.arguments?.getString("artistId").orEmpty()
            aId?.let { aid ->
                if (isImmersive()) ImmersiveArtistScreen(navHostController, aid, artistId)
                else ArtistScreen(navHostController, aid, artistId)
            }
        }
    }
}

private fun NavGraphBuilder.lookPage(
    route: String,
    classic: @Composable () -> Unit,
    immersive: @Composable () -> Unit,
) = page(route) {
    if (isImmersive()) immersive() else classic()
}
