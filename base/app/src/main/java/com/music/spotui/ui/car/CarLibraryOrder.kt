/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.car

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.local.LibraryOrder
import com.music.spotui.di.CarLibrary
import com.music.spotui.ui.immersive.screens.libraryOrderLabel
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText

/** The order of the library on the car's media screen, which has no place of its own to choose it. */
@Composable
fun LibrarySortRows() {
    Text(stringResource(R.string.filter_and_sort_sort_section_title), color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp))
    for (sort in CarLibrary.sorts) {
        // Never chosen: Spotify's own order, which is the recent one.
        val on = sort == LibraryOrder.sort || (sort == LibraryOrder.Sort.RECENTS && LibraryOrder.sort == LibraryOrder.Sort.CUSTOM)
        Row(
            Modifier.fillMaxWidth().selectable(selected = on, role = Role.RadioButton, onClick = { CarLibrary.choose(sort) })
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = on, onClick = null, modifier = Modifier.padding(horizontal = 8.dp),
                colors = RadioButtonDefaults.colors(selectedColor = AppAccent, unselectedColor = AppMuted))
            Text(stringResource(libraryOrderLabel(sort)), color = AppText, fontSize = 16.sp)
        }
    }
}
