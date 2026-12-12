package app.anereader.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.anereader.LibraryViewModel
import app.anereader.data.Library
import app.anereader.data.Work

/** Home -> Group (-> Group ...) -> Work (chapters) -> Reader. Works with one book skip the chapter list. */
@Composable
fun AppNav(library: Library, vm: LibraryViewModel) {
    val nav = rememberNavController()
    val idArg = { name: String -> listOf(navArgument(name) { type = NavType.LongType }) }
    val openWork = { work: Work ->
        if (work.bookCount == 1) nav.navigate("reader/${work.firstBookId}") else nav.navigate("books/${work.id}")
    }

    // A link from another app (MainActivity.takeLink): the reader opens at that passage. The position is
    // saved first, so the reader's usual "restore where you were" lands on it.
    val link = vm.pendingLink
    LaunchedEffect(link) {
        if (link == null) return@LaunchedEffect
        vm.pendingLink = null
        val id = library.findBook(link.workKey, link.bookRef)
            ?: library.workByKey(link.workKey)?.firstBookId
            ?: return@LaunchedEffect
        link.ref?.let { vm.prefs.savePosition(link.workKey, link.bookRef, it) }
        // Show the version the link names, beside the main text if it isn't already on screen.
        link.version?.let { vk ->
            val versions = library.bookContext(id)?.versions.orEmpty()
            if (versions.any { it.key == vk }) {
                val scope = versions.map { it.key }.sorted().joinToString(",")
                val cur = vm.prefs.layers(scope) ?: defaultLayers(versions)
                if (cur.primary != vk && vk !in cur.parallel) vm.prefs.saveLayers(scope, cur.copy(parallel = listOf(vk) + cur.parallel))
            }
        }
        if (link.inApp) nav.navigate("reader/$id") else nav.navigate("reader/$id") { popUpTo("home") }
    }

    NavHost(nav, startDestination = "home") {
        composable("home") {
            HomeScreen(
                library = library,
                prefs = vm.prefs,
                onGroup = { nav.navigate("group/$it") },
                onWork = openWork,
                onContinue = { nav.navigate("reader/$it") },
                onSaved = { nav.navigate("saved") },
                onAbout = { nav.navigate("about") },
                onSettings = { nav.navigate("settings") },
                onChat = { nav.navigate(vm.studyTab) },
                onReference = { nav.navigate("reference") },
                onGoTo = { vm.pendingLink = it.toLink() },
            )
        }
        composable("group/{groupId}", idArg("groupId")) { entry ->
            GroupScreen(
                library = library,
                groupId = entry.arguments!!.getLong("groupId"),
                onBack = { nav.popBackStack() },
                onGroup = { nav.navigate("group/$it") },
                onWork = openWork,
            )
        }
        composable("books/{workId}", idArg("workId")) { entry ->
            BooksScreen(
                library = library,
                workId = entry.arguments!!.getLong("workId"),
                onBack = { nav.popBackStack() },
                onBook = { nav.navigate("reader/$it") },
            )
        }
        composable("reader/{bookId}", idArg("bookId")) { entry ->
            ReaderScreen(
                library = library,
                vm = vm,
                bookId = entry.arguments!!.getLong("bookId"),
                onBack = { nav.popBackStack() },
                onOpenSettings = { nav.navigate("settings") },
                onOpenChat = { nav.navigate("chat") },
                onOpenReference = { nav.navigate("reference") },
                onGoToBook = { id ->
                    // Replace the current reader rather than stacking chapters.
                    nav.navigate("reader/$id") {
                        popUpTo("reader/{bookId}") { inclusive = true }
                    }
                },
            )
        }
        composable("saved") {
            SavedScreen(
                library = library,
                store = vm.translations,
                onBack = { nav.popBackStack() },
                onOpen = { nav.navigate("reader/$it") },
            )
        }
        composable("chat") {
            ChatScreen(
                vm = vm,
                onBack = { nav.popBackStack() },
                onOpenSettings = { nav.navigate("settings") },
                onOpenReference = { nav.navigate("reference") { popUpTo("chat") { inclusive = true } } },
            )
        }
        composable("reference") {
            ReferenceScreen(
                vm = vm,
                onBack = { nav.popBackStack() },
                onOpenSettings = { nav.navigate("settings") },
                onOpenChat = { nav.navigate("chat") { popUpTo("reference") { inclusive = true } } },
            )
        }
        composable("settings") {
            SettingsScreen(ai = vm.ai, prefs = vm.prefs, backup = vm.keysBackup, onBack = { nav.popBackStack() })
        }
        composable("about") {
            AboutScreen(library = library, vm = vm, onBack = { nav.popBackStack() })
        }
    }
}
