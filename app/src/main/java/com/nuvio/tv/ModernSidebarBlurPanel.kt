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
import androidx.compose.ui.draw.shadow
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
    opticalEngine: SidebarGlassEngine,
    compact: Boolean = false
): Modifier {
    val useOptical = blurEnabled && opticalEngine.frame(compact) != null && !opticalEngine.failed
    val useHaze = blurEnabled && !useOptical && hazeState != null &&
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    val useBlur = useOptical || useHaze
    val tint = remember(useBlur) {
        if (useBlur) Brush.verticalGradient(
            listOf(Color(0x70434C52), Color(0x50383E42), Color(0x5046433E))
        ) else Brush.verticalGradient(
            listOf(Color(0xFF414B54), Color(0xFF343B42))
        )
    }
    val rim = remember {
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.15f), Color.White.copy(alpha = 0.07f), Color.White.copy(alpha = 0.12f))
        )
    }
    val backdrop = if (useHaze && hazeState != null) {
        Modifier.hazeEffect(state = hazeState) {
            blurRadius = (56 * referenceScale).dp
            noiseFactor = if (compact) 0f else 0.012f
            inputScale = HazeInputScale.Fixed(0.66f)
        }
    } else Modifier
    return this
        .shadow(((if (compact) 16 else 32) * referenceScale).dp, shape, clip = false,
            ambientColor = Color.Black.copy(alpha = 0.40f), spotColor = Color.Black.copy(alpha = 0.40f))
        .clip(shape)
        .then(backdrop)
        .then(if (blurEnabled) Modifier.glassOpticalBackdrop(opticalEngine, compact) else Modifier)
        .background(tint, shape)
        .border((referenceScale).dp, rim, shape)
}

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
    opticalEngine: SidebarGlassEngine,
    panelShape: RoundedCornerShape,
    referenceScale: Float,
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
    var focusedRoute by remember { mutableStateOf<String?>(null) }
    var profileFocused by remember { mutableStateOf(false) }
    val focusEnabled = keepSidebarFocusDuringCollapse

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .sidebarGlassSurface(panelShape, referenceScale, useBlur, sidebarHazeState, opticalEngine)
            .padding(start = (15 * referenceScale).dp, end = (15 * referenceScale).dp, top = (20 * referenceScale).dp, bottom = (12 * referenceScale).dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height((50 * referenceScale).dp)
                .padding(horizontal = (19 * referenceScale).dp),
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
                        alpha = sidebarLabelAlpha
                    )
                }
            }
            Spacer(Modifier.width((8 * referenceScale).dp))
            SidebarClock(referenceScale)
        }
        Spacer(Modifier.height((58 * referenceScale).dp))
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy((4 * referenceScale).dp)
        ) {
            drawerItems.forEachIndexed { index, item ->
                key(item.route) {
                    GlassNavigationItem(
                        label = item.label,
                        iconRes = item.iconRes,
                        icon = item.icon,
                        referenceScale = referenceScale,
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
    Card(
        onClick = onClick,
        modifier = modifier
            .height((72 * referenceScale).dp)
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
                .height((72 * referenceScale).dp)
                .semantics {
                    contentDescription = label
                    role = Role.Tab
                    this.selected = selected
                }
                .padding(start = (6 * referenceScale).dp, end = (16 * referenceScale).dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size((66 * referenceScale).dp),
                contentAlignment = Alignment.Center
            ) {
                Box(modifier = Modifier.size((44 * referenceScale).dp).background(disc, CircleShape), contentAlignment = Alignment.Center) {
                if (icon != null) {
                    Icon(imageVector = icon, contentDescription = null, tint = ink, modifier = Modifier.size((26 * referenceScale).dp))
                } else if (iconRes != null) {
                    Icon(painter = rememberRawSvgPainter(iconRes), contentDescription = null, tint = ink, modifier = Modifier.size((26 * referenceScale).dp))
                }
                }
            }
            Spacer(Modifier.width((2 * referenceScale).dp))
            Text(
                text = label,
                color = ink,
                fontSize = (28 * referenceScale).sp,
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
