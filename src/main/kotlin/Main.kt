import activity.ActivityTracker
import ui.intro.Intro as OpeningSting
import ui.intro.IntroSound
import ui.theme.Fraunces
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.mossip.auraplayer.engine.AuraPlayer
import components.FullscreenTitleBarView
import components.layouts.Sidebar
import components.titleBarView
import mvvm.ShareViewModels
import navigation.LocalTabs
import navigation.ModalListener
import navigation.NavSystem
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.standalone.theme.*
import org.jetbrains.jewel.intui.window.decoratedWindow
import org.jetbrains.jewel.intui.window.styling.dark
import org.jetbrains.jewel.intui.window.styling.light
import org.jetbrains.jewel.ui.ComponentStyling
import org.jetbrains.jewel.window.DecoratedWindow
import org.jetbrains.jewel.window.styling.TitleBarColors
import org.jetbrains.jewel.window.styling.TitleBarStyle
import player.GlobalPlayerProvider
import player.LocalPlayer
import player.PlayerUI
import presentation.PresentationHost
import presentation.PresentationWindowHost
import ui.db.DBConfig
import ui.screens.NavHost
import ui.theme.LocalTheme
import ui.theme.LocalUi
import ui.theme.ThemeUI

@OptIn(ExperimentalFoundationApi::class)
fun main(args: Array<String>) {
    parsers.bt.openSql = { parsers.bt.JdbcSql(it) }
     // started from the backup copy to install an update: only the updater window
     if (args.firstOrNull() == "--updater") { update.runUpdater(args.getOrNull(1)); return }
     initialiseNetwork()
     update.Updates.onStartup()

     application {
         val textStyle = JewelTheme.createDefaultTextStyle()
         val engine = remember { AuraPlayer() }
         val windowState = rememberWindowState(size = DpSize(1390.dp, 865.dp))
         val configViewModel = ShareViewModels.globalViewModel
         val shouldHide = configViewModel.shouldHide.collectAsState()
         val shouldHideSidebar = remember { mutableStateOf(
             loadData<Boolean>("should_hide_sidebar") ?: false
         ) }
         val isHideSidebarHovered = remember { mutableStateOf(false) }
         val localFullscreen by configViewModel.localFullscreen.collectAsState()
         // the opening sting, over the window while the app loads underneath
         var intro by remember { mutableStateOf(true) }

         ThemeUI {
             val theme = LocalTheme.current
             val ui = LocalUi.current

             val themeDefinition =
                 if (ui.value.isDark()) {
                     JewelTheme.darkThemeDefinition(defaultTextStyle = textStyle)
                 } else {
                     JewelTheme.lightThemeDefinition(defaultTextStyle = textStyle)
                 }

             val titleStyle = TitleBarColors(
                 background = theme.colors.menu,
                 inactiveBackground = theme.colors.menu,
                 content = theme.colors.text,
                 border = Color.Unspecified,

                 fullscreenControlButtonsBackground = theme.colors.text,
                 titlePaneButtonHoveredBackground = theme.colors.text,
                 titlePaneButtonPressedBackground = theme.colors.text,
                 titlePaneCloseButtonHoveredBackground = theme.colors.text,
                 titlePaneCloseButtonPressedBackground = theme.colors.text,

                 iconButtonHoveredBackground = theme.colors.text,
                 iconButtonPressedBackground = theme.colors.text,

                 dropdownHoveredBackground = theme.colors.text,
                 dropdownPressedBackground = theme.colors.text
             )

             IntUiTheme(
                 theme = themeDefinition,
                 styling = ComponentStyling.default().decoratedWindow(
                     titleBarStyle =
                         when(ui.value) {
                             IntUiThemes.Light -> TitleBarStyle.light(
                                 colors = titleStyle
                             )
                             IntUiThemes.Dark -> {
                                 TitleBarStyle.dark(
                                     colors = titleStyle
                                 )
                             }
                             IntUiThemes.System ->
                                 if (ui.value.isDark()) {
                                     TitleBarStyle.dark(
                                         colors = titleStyle
                                     )
                                 } else {
                                     TitleBarStyle.light(
                                         colors = titleStyle
                                     )
                                 }
                         }
                 ),
                 swingCompatMode = false
             ) {
                 PresentationHost {
                     GlobalPlayerProvider(engine) {
                         NavSystem {
                             val navigator = LocalTabs.current
                             val localPlayer = LocalPlayer.current
                             ActivityTracker()

                             val windowController = presentation.LocalWindowController.current
                             DecoratedWindow(
                                 onCloseRequest = {
                                     update.Updates.installOnQuitIfAsked()
                                     quit(engine, windowController) { exitApplication() }
                                 },
                                 onPreviewKeyEvent = { keyEvent ->
                                     if (keyEvent.key == Key.F11 && keyEvent.type == KeyEventType.KeyDown) {
                                         configViewModel.toggleLocalFullscreen()
                                         true
                                     } else false
                                 },
                                 visible = true,
                                 state = windowState,
                                 title = "The Guide",
                                 icon = painterResource("icons/logo.png"),
                             ) {
                                 val awtColor = java.awt.Color(18, 18, 18)
                                 window.background = awtColor
                                 window.rootPane.background = awtColor
                                 window.contentPane.background = awtColor

                                 update.Updates.quitApp = { quit(engine, windowController) { exitApplication() } }
                                 ModalListener(window) {
                                     Row(modifier = Modifier.fillMaxSize().background(theme.colors.surface)) {
                                         if(!shouldHide.value && !shouldHideSidebar.value) {
                                             Sidebar(shouldHideSidebar, shouldHide.value, isHideSidebarHovered)
                                         }
                                         Column(modifier = Modifier.fillMaxSize()){
                                             if(localFullscreen) {
                                                 FullscreenTitleBarView()
                                             } else {
                                                 titleBarView(if (shouldHide.value) 1.dp else 38.dp, shouldHideSidebar, onHovered = isHideSidebarHovered)
                                             }
                                             Box(
                                                 modifier = Modifier.fillMaxSize(),
                                                 contentAlignment = Alignment.Center
                                             ) {
                                                 if(shouldHide.value) DBConfig(configViewModel) else NavHost(navigator)
                                                 if(!shouldHide.value) presentation.BackToPresentation(Modifier.align(Alignment.BottomEnd).padding(bottom = 24.dp, end = 24.dp))
                                                 presentation.DeckAudioSync()
                                                 if(!shouldHide.value) presentation.TableUpdatedNotice(Modifier.align(Alignment.TopCenter).padding(top = 16.dp))
                                                 if(localFullscreen) {
                                                     Box(Modifier.align(Alignment.BottomStart)) {
                                                         PlayerUI(engine)
                                                     }
                                                 }
                                             }
                                         }
                                     }

                                     if(shouldHideSidebar.value) {
                                         Sidebar(shouldHideSidebar, shouldHide.value, isHideSidebarHovered)
                                     }
                                     components.global.UpdateOverlay()
                                     components.global.EnglishAskOverlay()
                                     if (intro) OpeningSting(Fraunces, wide = true, reducedMotion = false, onSound = IntroSound::play, onDone = { intro = false })
                                 }
                             }

//                             if(!localFullscreen) {
//
//                             } else {
//                                 Window(
//                                     onCloseRequest = {
//                                         engine.release()
//                                         exitApplication()
//                                     },
//                                     onPreviewKeyEvent = { keyEvent ->
//                                         if (keyEvent.key == Key.F11 && keyEvent.type == KeyEventType.KeyDown) {
//                                             if(localPlayer.isPlaying.value) {
//                                                 engine.setPause(true)
//                                                 wasPlayerOn = true
//                                             }
//                                             configViewModel.toggleLocalFullscreen()
//                                             true
//                                         } else false
//                                     },
//                                     undecorated = true,
//                                     resizable = false,
//                                     state = rememberWindowState(
//                                         placement = WindowPlacement.Fullscreen,
//                                     ),
//                                     icon = painterResource("icons/logo.png")
//                                 ) {
//                                     LaunchedEffect(wasPlayerOn) {
//                                         if(wasPlayerOn) {
//                                             wasPlayerOn = false
//                                             engine.setPause(false)
//                                         }
//                                     }
//
//                                     Row(modifier = Modifier.fillMaxSize().background(theme.colors.surface)) {
//                                         if(!shouldHide.value && !shouldHideSidebar.value) {
//                                             Sidebar(shouldHideSidebar, shouldHide.value, isHideSidebarHovered)
//                                         }
//                                         Column(modifier = Modifier.fillMaxSize()){
//                                             FullscreenTitleBarView()
//                                             Box(
//                                                 modifier = Modifier.fillMaxSize(),
//                                                 contentAlignment = Alignment.Center
//                                             ) {
//                                                 NavHost(navigator)
//                                                 Box(Modifier.align(Alignment.BottomStart)) {
//                                                     PlayerUI(engine)
//                                                 }
//                                             }
//                                         }
//                                     }
//
//                                     if(shouldHideSidebar.value) {
//                                         Sidebar(shouldHideSidebar, shouldHide.value, isHideSidebarHovered)
//                                     }
//                                 }
//                             }
                         }

                         PresentationWindowHost()
                     }
                 }
             }
         }
     }
}

/**
 * Closes the presentation windows and live sharing first, then lets the windows go and stops the player off the UI
 * thread: releasing it on the UI thread while a presentation was still drawing froze the app on close.
 */
private fun quit(engine: AuraPlayer, windows: presentation.WindowController, exit: () -> Unit) {
    runCatching { engine.setPause(true) }
    windows.closePresentation()
    runCatching { live.LiveHost.stop() }
    exit()
    kotlin.concurrent.thread(name = "guide-shutdown") {
        val release = kotlin.concurrent.thread(isDaemon = true) {
            runCatching { player.EnglishBed.release() }
            runCatching { engine.release() }
        }
        release.join(3000)
        kotlin.system.exitProcess(0)
    }
}
