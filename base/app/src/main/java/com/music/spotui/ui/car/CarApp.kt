/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.car

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.compose.rememberNavController
import com.music.spotui.ui.navigation.MyNavHost
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.screens.Entry
import com.music.spotui.ui.theme.PageFill

/**
 * The app's pages in a car (Android Automotive OS). Its media screen draws the library and the player,
 * the same whether it drives or not; its settings button opens these: the settings and what they lead to.
 */
@Composable
fun CarApp() = MyNavHost(rememberNavController(), Modifier.fillMaxSize().background(PageFill), startDestination = Routes.Settings.route)

/** The car's media screen asked for an account: back to it once there is one. */
@Composable
fun LeaveOnceSignedIn(entry: Entry) {
    val activity = LocalActivity.current
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(entry) {
        if (entry == Entry.WELCOME || entry == Entry.ACCOUNT) asked = true
        else if (entry == Entry.APP && asked) activity?.finish()
    }
}
