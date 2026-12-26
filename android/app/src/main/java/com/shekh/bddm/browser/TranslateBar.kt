package com.shekh.bddm.browser

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shekh.bddm.data.TranslateEngine
import com.shekh.bddm.ui.BDDMTheme

/**
 * Item 207: small rounded bar under the address bar while a page is translated.
 */
@Composable
fun TranslateBar(
    lang: String,
    failed: Boolean,
    onPick: (String) -> Unit,
    onShowOriginal: () -> Unit,
    onClose: () -> Unit,
) {
    val c = BDDMTheme.colors
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = c.surface,
        border = BorderStroke(1.dp, c.border),
        shadowElevation = 4.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(c.accentContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Translate, null, tint = c.accent, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    if (failed) "Couldn't translate this page. Check your connection."
                    else "Translated to " + TranslateEngine.languageName(lang),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onShowOriginal, contentPadding = PaddingValues(horizontal = 10.dp)) {
                    Text(if (failed) "Dismiss" else "Show original", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Close, "Hide translate bar", tint = c.textSecondary, modifier = Modifier.size(17.dp))
                }
            }
            if (!failed) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp, end = 8.dp)) {
                    items(TranslateEngine.LANGUAGES) { (code, name) ->
                        val selected = code == lang
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(if (selected) c.accentContainer else c.neutral)
                                .border(1.dp, if (selected) c.accent else c.border, RoundedCornerShape(99.dp))
                                .clickable { if (!selected) onPick(code) }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        ) {
                            Text(
                                name,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) c.onAccentContainer else c.textSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}
