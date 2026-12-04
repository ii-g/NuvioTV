package com.nuvio.tv

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.nuvio.tv.ui.components.BrandWordmark
import com.nuvio.tv.ui.components.ProfileAvatarCircle
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.rememberRawSvgPainter
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.hazeEffect
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

// Reference proportions: 250dp panel, 52dp row pitch, 30dp icon discs.
// The panel wraps its content instead of consuming the full screen height.
private val GlassRowHeight = 52.dp
private val GlassIconDiscSize = 30.dp
private val GlassFocusedColor = Color(0xFFF5F5F9)
private val GlassFocusedInk = Color(0xFF4E5662)
private val GlassIdleInk = Color(0xFFF5F5F7)

@Composable
internal fun ModernSidebarBlurPanel(
    drawerItems: List<DrawerItem>,
    selectedDrawerRoute: String?,
    keepSidebarFocusDuringCollapse: Boolean,
    sidebarLabelAlpha: Float,
    sidebarIconScale: Float,
    sidebarExpandProgress: Float,
    blurEnabled: Boolean,
    sidebarHazeState: HazeState,
    panelShape: RoundedCornerShape,
    drawerItemFocusRequesters: Map<String, FocusRequester>,
    onDrawerItemFocused: (Int) -> Unit,
    onDrawerItemClick: (String) -> Unit,
    activeProfileName: String,
    activeProfileColorHex: String,
    activeProfileAvatarImageUrl: String?,
    showProfileSelector: Boolean,
    onSwitchProfile: () -> Unit
) {
    val useBlur = blurEnabled && sidebarExpandProgress > 0.01f
    val blurModifier = if (useBlur) {
        Modifier.hazeEffect(state = sidebarHazeState) {
            blurRadius = 28.dp
            noiseFactor = 0.018f
            inputScale = HazeInputScale.Fixed(0.66f)
        }
    } else Modifier

    // Keep the glass translucent so actual poster colors bleed through.
    // Older devices and the disabled-blur preference use a readable solid fallback.
    val glassTint = remember(useBlur) {
        if (useBlur) Brush.verticalGradient(
            listOf(Color(0x7045525C), Color(0x50404A51), Color(0x604F504D))
        ) else Brush.verticalGradient(
            listOf(Color(0xFF414B54), Color(0xFF343B42))
        )
    }
    val glassRim = remember {
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.12f), Color.White.copy(alpha = 0.20f))
        )
    }
    var focusedRoute by remember { mutableStateOf<String?>(null) }
    var profileFocused by remember { mutableStateOf(false) }
    val focusEnabled = keepSidebarFocusDuringCollapse

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(panelShape)
            .then(blurModifier)
            .background(glassTint, panelShape)
            .border(0.8.dp, glassRim, panelShape)
            .padding(horizontal = 12.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showProfileSelector && activeProfileName.isNotEmpty()) {
                GlassProfileItem(
                    profileName = activeProfileName,
                    profileColorHex = activeProfileColorHex,
                    profileAvatarImageUrl = activeProfileAvatarImageUrl,
                    focusEnabled = focusEnabled,
                    onFocusChanged = {
                        profileFocused = it
                        if (it) onDrawerItemFocused(drawerItems.size)
                    },
                    onClick = onSwitchProfile,
                    modifier = Modifier.weight(1f)
                )
            } else if (activeProfileName.isNotEmpty()) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    ProfileAvatarCircle(name = activeProfileName, colorHex = activeProfileColorHex, size = 35.dp, avatarImageUrl = activeProfileAvatarImageUrl, imageCrossfade = false)
                    Spacer(Modifier.width(8.dp))
                    Text(text = activeProfileName, color = GlassIdleInk, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            } else {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    BrandWordmark(
                        contentDescription = stringResource(R.string.app_name),
                        modifier = Modifier.width(100.dp).height(28.dp),
                        alpha = sidebarLabelAlpha
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            SidebarClock()
        }
        Spacer(Modifier.height(31.dp))
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            drawerItems.forEachIndexed { index, item ->
                key(item.route) {
                    GlassNavigationItem(
                        label = item.label,
                        iconRes = item.iconRes,
                        icon = item.icon,
                        selected = selectedDrawerRoute == item.route,
                        highlighted = focusedRoute == item.route ||
                            (focusedRoute == null && !profileFocused && selectedDrawerRoute == item.route),
                        focusEnabled = focusEnabled,
                        onFocusChanged = { focused ->
                            if (focused) {
                                focusedRoute = item.route
                                onDrawerItemFocused(index)
                            } else if (focusedRoute == item.route) {
                                focusedRoute = null
                            }
                        },
                        onClick = { onDrawerItemClick(item.route) },
                        modifier = Modifier.fillMaxWidth()
                            .focusRequester(drawerItemFocusRequesters.getValue(item.route))
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarClock() {
    val locale = Locale.getDefault()
    val format = remember(locale) { SimpleDateFormat("HH:mm", locale) }
    var time by remember(format) { mutableStateOf(format.format(Date())) }
    LaunchedEffect(format) {
        while (true) {
            val now = System.currentTimeMillis()
            time = format.format(Date(now))
            delay(60_000L - now % 60_000L)
        }
    }
    Text(
        text = time,
        color = GlassIdleInk.copy(alpha = 0.9f),
        fontSize = 16.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1
    )
}

@Composable
private fun GlassNavigationItem(
    label: String,
    iconRes: Int?,
    icon: ImageVector?,
    selected: Boolean,
    highlighted: Boolean,
    focusEnabled: Boolean,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(50)
    val background by animateColorAsState(
        targetValue = if (highlighted) GlassFocusedColor else Color.Transparent,
        animationSpec = tween(140),
        label = "glassRowBackground"
    )
    val ink by animateColorAsState(
        targetValue = if (highlighted) GlassFocusedInk else GlassIdleInk,
        animationSpec = tween(140),
        label = "glassRowInk"
    )
    val disc by animateColorAsState(
        targetValue = if (highlighted) Color(0xFFE2E5F0) else Color.White.copy(alpha = 0.20f),
        animationSpec = tween(140),
        label = "glassIconDisc"
    )
    Card(
        onClick = onClick,
        modifier = modifier
            .height(GlassRowHeight)
            .onFocusChanged { onFocusChanged(it.hasFocus) }
            .focusProperties { canFocus = focusEnabled },
        colors = CardDefaults.colors(containerColor = background, focusedContainerColor = background),
        border = CardDefaults.border(
            border = androidx.tv.material3.Border.None,
            focusedBorder = androidx.tv.material3.Border.None
        ),
        shape = CardDefaults.shape(shape = shape),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(GlassRowHeight)
                .semantics {
                    contentDescription = label
                    role = Role.Tab
                    this.selected = selected
                }
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(GlassIconDiscSize).background(disc, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (icon != null) {
                    Icon(imageVector = icon, contentDescription = null, tint = ink, modifier = Modifier.size(19.dp))
                } else if (iconRes != null) {
                    Icon(painter = rememberRawSvgPainter(iconRes), contentDescription = null, tint = ink, modifier = Modifier.size(19.dp))
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = label,
                color = ink,
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun GlassProfileItem(
    profileName: String,
    profileColorHex: String,
    profileAvatarImageUrl: String?,
    focusEnabled: Boolean,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = if (focused) GlassFocusedColor else Color.Transparent,
        animationSpec = tween(140),
        label = "glassProfileBackground"
    )
    val ink = if (focused) GlassFocusedInk else GlassIdleInk
    Card(
        onClick = onClick,
        modifier = modifier
            .height(44.dp)
            .onFocusChanged {
                focused = it.hasFocus
                onFocusChanged(it.hasFocus)
            }
            .focusProperties { canFocus = focusEnabled },
        colors = CardDefaults.colors(containerColor = bg, focusedContainerColor = bg),
        border = CardDefaults.border(
            border = androidx.tv.material3.Border.None,
            focusedBorder = androidx.tv.material3.Border.None
        ),
        shape = CardDefaults.shape(shape = RoundedCornerShape(50)),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(44.dp)
                .semantics { contentDescription = profileName; role = Role.Button }
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ProfileAvatarCircle(
                name = profileName,
                colorHex = profileColorHex,
                size = 35.dp,
                avatarImageUrl = profileAvatarImageUrl,
                imageCrossfade = false
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = profileName,
                color = ink,
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
                style = androidx.tv.material3.MaterialTheme.typography.titleLarge.copy(
                    textDirection = profileName.contentTextDirection()
                )
            )
        }
    }
}
