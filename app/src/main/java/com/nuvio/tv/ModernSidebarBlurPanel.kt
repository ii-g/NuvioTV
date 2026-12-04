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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentSize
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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

// Independent implementation using measured reference geometry at 1920x1080.
// Scale by the viewport in dp, not by device pixels or a fixed TV density.
private val GlassFocusedColor = Color(0xFFF7F7FA)
private val GlassFocusedInk = Color(0xFF3F4650)
private val GlassIdleInk = Color(0xF0FFFFFF)

// Shared material: experimental GLES optical backdrop, with Haze/solid fallback.
@Composable
internal fun Modifier.sidebarGlassSurface(
    shape: RoundedCornerShape,
    referenceScale: Float,
    blurEnabled: Boolean,
    hazeState: HazeState?,
    opticalEngine: SidebarGlassEngine
): Modifier {
    val useOptical = blurEnabled && opticalEngine.frame != null && opticalEngine.currentRegion() != null && !opticalEngine.failed
    val useHaze = blurEnabled && !useOptical && hazeState != null &&
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    // GLES has already applied the material color transform. Do not darken it twice.
    val tint = remember(useOptical, useHaze) {
        when {
            useOptical -> Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
            useHaze -> Brush.verticalGradient(listOf(Color(0x70434C52), Color(0x50383E42)))
            else -> Brush.verticalGradient(listOf(Color(0xFF414B54), Color(0xFF343B42)))
        }
    }
    val rim = remember {
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.15f), Color.White.copy(alpha = 0.07f), Color.White.copy(alpha = 0.12f))
        )
    }
    val backdrop = if (useHaze && hazeState != null) {
        Modifier.hazeEffect(state = hazeState) {
            blurRadius = (90 * referenceScale).dp
            noiseFactor = 0f
            inputScale = HazeInputScale.Fixed(0.66f)
        }
    } else Modifier
    return this
        .shadow((32 * referenceScale).dp, shape, clip = false,
            ambientColor = Color.Black.copy(alpha = 0.40f), spotColor = Color.Black.copy(alpha = 0.40f))
        .clip(shape)
        .then(backdrop)
        .then(if (blurEnabled) Modifier.glassOpticalBackdrop(opticalEngine) else Modifier)
        .background(tint, shape)
        .border((referenceScale).dp, rim, shape)
}

/**
 * The selected route is one persistent keyed row in both states. Its icon, text,
 * focus pill and geometry interpolate in place instead of swapping composables.
 */
@Composable
internal fun ModernSidebarBlurPanel(
    drawerItems: List<DrawerItem>,
    selectedDrawerRoute: String?,
    compactRoute: String,
    keepSidebarFocusDuringCollapse: Boolean,
    sidebarExpandProgress: Float,
    compactLabelProgress: Float,
    compactWidth: Float,
    referenceScale: Float,
    drawerItemFocusRequesters: Map<String, FocusRequester>,
    onDrawerItemFocused: (Int) -> Unit,
    onDrawerItemClick: (String) -> Unit,
    onExpand: () -> Unit,
    activeProfileName: String,
    activeProfileColorHex: String,
    activeProfileAvatarImageUrl: String?,
    showProfileSelector: Boolean,
    onSwitchProfile: () -> Unit
) {
    var focusedRoute by remember { mutableStateOf<String?>(null) }
    var profileFocused by remember { mutableStateOf(false) }
    val focusEnabled = keepSidebarFocusDuringCollapse
    val p = sidebarExpandProgress.coerceIn(0f, 1f)
    val reveal = ((p - 0.20f) / 0.80f).coerceIn(0f, 1f)
    fun mix(from: Float, to: Float, fraction: Float = p): Float = from + (to - from) * fraction

    Box(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .offset(x = (34 * referenceScale).dp, y = (20 * referenceScale).dp)
                .width((290 * referenceScale).dp)
                .height((50 * referenceScale).dp)
                .graphicsLayer { alpha = reveal },
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showProfileSelector && activeProfileName.isNotEmpty()) {
                GlassProfileItem(
                    profileName = activeProfileName,
                    profileColorHex = activeProfileColorHex,
                    profileAvatarImageUrl = activeProfileAvatarImageUrl,
                    referenceScale = referenceScale,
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
                    ProfileAvatarCircle(name = activeProfileName, colorHex = activeProfileColorHex, size = (50 * referenceScale).dp, avatarImageUrl = activeProfileAvatarImageUrl, imageCrossfade = false)
                    Spacer(Modifier.width((8 * referenceScale).dp))
                    Text(text = activeProfileName, color = GlassIdleInk, fontSize = (25 * referenceScale).sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            } else {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    BrandWordmark(
                        contentDescription = stringResource(R.string.app_name),
                        modifier = Modifier.width((150 * referenceScale).dp).height((40 * referenceScale).dp),
                        alpha = 1f
                    )
                }
            }
            Spacer(Modifier.width((8 * referenceScale).dp))
            SidebarClock(referenceScale)
        }
        drawerItems.forEachIndexed { index, item ->
            key(item.route) {
                val shared = item.route == compactRoute
                val rowY = 128f + index * 76f
                val alpha = if (shared) 1f else reveal
                val rowWidth = if (shared) mix(compactWidth, 328f) else 328f
                val rowHeight = if (shared) mix(60f, 72f) else 72f
                val rowStart = if (shared) mix(0f, 15f) else 15f
                val rowTop = if (shared) mix(0f, rowY) else rowY - (1f - p) * 12f
                val rowMorph = if (shared) p else 1f
                GlassNavigationItem(
                    label = item.label,
                    iconRes = item.iconRes,
                    icon = item.icon,
                    referenceScale = referenceScale,
                    selected = selectedDrawerRoute == item.route,
                    highlighted = focusedRoute == item.route ||
                        (focusedRoute == null && !profileFocused && selectedDrawerRoute == item.route),
                    focusEnabled = focusEnabled,
                    morph = rowMorph,
                    rowHeight = rowHeight,
                    labelAlpha = if (shared) mix(compactLabelProgress, 1f) else 1f,
                    onFocusChanged = { focused ->
                        if (focused) {
                            focusedRoute = item.route
                            onDrawerItemFocused(index)
                        } else if (focusedRoute == item.route) {
                            focusedRoute = null
                        }
                    },
                    onClick = {
                        if (focusEnabled) onDrawerItemClick(item.route)
                        else if (shared) onExpand()
                    },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .wrapContentSize(Alignment.TopStart, unbounded = true)
                        .offset(x = (rowStart * referenceScale).dp, y = (rowTop * referenceScale).dp)
                        .width((rowWidth * referenceScale).dp)
                        .graphicsLayer { this.alpha = alpha }
                        .focusRequester(drawerItemFocusRequesters.getValue(item.route))
                )
            }
        }
    }
}

@Composable
private fun SidebarClock(referenceScale: Float) {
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
        fontSize = (25 * referenceScale).sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1
    )
}

@Composable
private fun GlassNavigationItem(
    label: String,
    iconRes: Int?,
    icon: ImageVector?,
    referenceScale: Float,
    selected: Boolean,
    highlighted: Boolean,
    focusEnabled: Boolean,
    morph: Float,
    rowHeight: Float,
    labelAlpha: Float,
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
        targetValue = if (highlighted) Color(0xFFE2E5EF) else Color.White.copy(alpha = 0.15f),
        animationSpec = tween(140),
        label = "glassIconDisc"
    )
    fun mix(from: Float, to: Float) = from + (to - from) * morph
    val rowBackground = lerp(Color.Transparent, background, morph)
    val rowInk = lerp(GlassIdleInk, ink, morph)
    val rowDisc = lerp(Color.White.copy(alpha = 0.20f), disc, morph)
    Card(
        onClick = onClick,
        modifier = modifier
            .height((rowHeight * referenceScale).dp)
            .onFocusChanged { onFocusChanged(it.hasFocus) }
            .focusProperties { canFocus = focusEnabled },
        colors = CardDefaults.colors(containerColor = rowBackground, focusedContainerColor = rowBackground),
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
                .height((rowHeight * referenceScale).dp)
                .semantics {
                    contentDescription = label
                    role = Role.Tab
                    this.selected = selected
                }
                .padding(start = (mix(5f, 6f) * referenceScale).dp, end = (mix(5f, 16f) * referenceScale).dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size((mix(50f, 66f) * referenceScale).dp),
                contentAlignment = Alignment.Center
            ) {
                Box(modifier = Modifier.size((mix(50f, 44f) * referenceScale).dp).background(rowDisc, CircleShape), contentAlignment = Alignment.Center) {
                if (icon != null) {
                    Icon(imageVector = icon, contentDescription = null, tint = rowInk, modifier = Modifier.size((mix(34f, 26f) * referenceScale).dp))
                } else if (iconRes != null) {
                    Icon(painter = rememberRawSvgPainter(iconRes), contentDescription = null, tint = rowInk, modifier = Modifier.size((mix(34f, 26f) * referenceScale).dp))
                }
                }
            }
            Spacer(Modifier.width((mix(10f, 2f) * referenceScale).dp))
            Text(
                text = label,
                color = rowInk,
                fontSize = (28 * referenceScale).sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).graphicsLayer { alpha = labelAlpha }
            )
        }
    }
}

@Composable
private fun GlassProfileItem(
    profileName: String,
    profileColorHex: String,
    profileAvatarImageUrl: String?,
    referenceScale: Float,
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
            .height((50 * referenceScale).dp)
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
            modifier = Modifier.fillMaxWidth().height((50 * referenceScale).dp)
                .semantics { contentDescription = profileName; role = Role.Button }
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ProfileAvatarCircle(
                name = profileName,
                colorHex = profileColorHex,
                size = (50 * referenceScale).dp,
                avatarImageUrl = profileAvatarImageUrl,
                imageCrossfade = false
            )
            Spacer(Modifier.width((8 * referenceScale).dp))
            Text(
                text = profileName,
                color = ink,
                fontSize = (25 * referenceScale).sp,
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
