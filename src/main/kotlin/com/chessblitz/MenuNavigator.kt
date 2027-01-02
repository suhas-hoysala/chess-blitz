package com.chessblitz

import java.awt.CardLayout
import javax.swing.JPanel

internal enum class MenuScreen { HOME, PLAY, SETTINGS, ACTIVITY }

/** Keep each screen mounted so returning from another screen preserves the round and log. */
internal class MenuNavigator : JPanel(CardLayout()) {
    var currentScreen: MenuScreen = MenuScreen.HOME
        private set

    fun register(screen: MenuScreen, content: JPanel) = add(content, screen.name)

    fun showScreen(screen: MenuScreen) {
        (layout as CardLayout).show(this, screen.name)
        currentScreen = screen
    }
}
