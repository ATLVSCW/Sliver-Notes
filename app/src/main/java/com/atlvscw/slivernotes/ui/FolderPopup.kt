package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * First launch pop-up (item 103.1, sheet 37) and the missing folder pop-up (item 103.9).
 * Only this pop-up shows until a folder is chosen; there is no Skip.
 */
@Composable
fun FolderPopup(title: String, buttonText: String, darkMode: Boolean, onOpenFiles: () -> Unit, note: String? = null) {
    val screen = if (darkMode) SliverColors.HomeDark else SliverColors.HomeLight
    val outline = if (darkMode) SliverColors.BrightViolet else SliverColors.SliverPurple
    val titleColor = if (darkMode) SliverColors.BrightViolet else SliverColors.SliverPurple
    val words = if (darkMode) SliverColors.GraphiteDark else SliverColors.Graphite
    // In dark mode the button outline stays Sliver purple (C.7).
    val buttonOutline = SliverColors.SliverPurple

    Box(
        modifier = Modifier.fillMaxSize().background(screen).safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .widthIn(max = 380.dp)
                .fillMaxWidth()
                .background(screen, RoundedCornerShape(16.dp))
                .border(2.dp, outline, RoundedCornerShape(16.dp))
                .padding(24.dp),
        ) {
            Text(text = title, color = titleColor, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            // What the folder holds, on the first launch only (the designer, item 512).
            if (note != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(text = note, color = words, fontSize = 15.sp)
            }
            Spacer(modifier = Modifier.height(24.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .border(2.dp, buttonOutline, RoundedCornerShape(22.dp))
                    .clickable(role = Role.Button, onClick = onOpenFiles),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = buttonText, color = words, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}
