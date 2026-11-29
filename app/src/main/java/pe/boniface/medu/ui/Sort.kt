package pe.boniface.medu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import pe.boniface.medu.ui.design.*

/**
 * One way to sort a page. [directional] options sort ↑ or ↓ (picking the chosen one again flips
 * it); the others, such as a default order, have no direction.
 */
data class SortOption(
    val id: String,
    val label: String,
    val directional: Boolean = true,
    /** The direction this option starts in when switched to; null keeps the current one. */
    val startsDescending: Boolean? = null,
)

/** A page's sort: which option, and which way. */
data class SortState(val option: String, val descending: Boolean)

/** What picking [option] does to [current]: the chosen option flips direction, another is chosen as it is. */
fun SortState.pick(option: SortOption): SortState =
    if (option.id == this.option) copy(descending = option.directional && !descending)
    else SortState(option.id, descending = option.directional && (option.startsDescending ?: descending))

/**
 * The sort control every page uses: an icon-only ⇅ button whose menu lists [options]. The chosen
 * option shows its direction; tapping it again flips ↑/↓, and the menu stays open so the flip shows.
 */
@Composable
fun SortButton(options: List<SortOption>, state: SortState, onChange: (SortState) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        // A plain icon button, like the rest of the top bar.
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.SwapVert, "Sort", tint = if (open) C.p.accentInk else C.p.textDim)
        }
        AppMenu(open, onDismiss = { open = false }) {
            Text(
                "Sort by", color = C.p.textFaint, style = Typo.labelMedium,
                modifier = Modifier.padding(start = Space.l, end = Space.l, top = Space.xs, bottom = Space.xs),
            )
            for (o in options) {
                val chosen = o.id == state.option
                DropdownMenuItem(
                    text = {
                        Text(
                            o.label, color = if (chosen) C.p.accentInk else C.p.text, style = Typo.bodyLarge,
                            fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                        )
                    },
                    trailingIcon = {
                        when {
                            o.directional -> Box(
                                Modifier.size(28.dp).clip(CircleShape).background(if (chosen) C.p.raised else androidx.compose.ui.graphics.Color.Transparent),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    if (chosen && state.descending) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
                                    if (chosen && state.descending) "Descending" else "Ascending",
                                    tint = if (chosen) C.p.accentInk else C.p.textFaint, modifier = Modifier.size(18.dp),
                                )
                            }
                            chosen -> Icon(Icons.Rounded.Check, null, tint = C.p.accentInk, modifier = Modifier.size(18.dp))
                            else -> Spacer(Modifier.width(28.dp))
                        }
                    },
                    onClick = { onChange(state.pick(o)) },
                )
            }
        }
    }
}

/** Every dropdown menu in the app: raised colour, rounded, no outline or shadow, just under its anchor. */
@Composable
fun AppMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded, onDismissRequest = onDismiss, containerColor = C.p.raised,
        shadowElevation = 0.dp, tonalElevation = 0.dp, border = null,
        shape = RoundedCornerShape(14.dp), offset = androidx.compose.ui.unit.DpOffset(0.dp, 4.dp),
        content = content,
    )
}
