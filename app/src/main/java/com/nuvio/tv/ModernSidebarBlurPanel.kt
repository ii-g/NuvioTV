package com.nuvio.tv

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.tv.material3.LocalTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp as lerpFloat
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.nuvio.tv.domain.model.AppTheme
import com.nuvio.tv.domain.model.MemberTier
import com.nuvio.tv.sidebar.render.SidebarGpuMaterial
import com.nuvio.tv.sidebar.render.sidebarGpuBackdrop
import com.nuvio.tv.ui.theme.NuvioMotion
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.theme.accentBrush
import com.nuvio.tv.ui.components.BrandWordmark
import com.nuvio.tv.ui.components.ProfileAvatarCircle
import com.nuvio.tv.ui.components.badgeStyle
import com.nuvio.tv.ui.components.rememberMemberBadgeGradientBrush
import com.nuvio.tv.ui.membership.Membership
import com.nuvio.tv.ui.util.rememberRawSvgPainter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// Independent implementation using measured reference geometry at 1920x1080.
// Scale by the viewport in dp, not by device pixels or a fixed TV density.
private val GlassFocusedColor = Color.White.copy(alpha = 0.90f)
private val GlassFocusedInk = Color.Black
private val GlassIdleInk = Color.White.copy(alpha = 0.80f)
private val GlassSelectedColor = Color.White.copy(alpha = 0.10f)

internal const val SIDEBAR_COMPACT_HEIGHT = 60f
internal const val SIDEBAR_PILL_INSET = 59f

internal fun sidebarCompactIndicatorWidth(pillWidth: Float, circleProgress: Float): Float =
    lerpFloat(pillWidth, SIDEBAR_COMPACT_HEIGHT, circleProgress.coerceIn(0f, 1f))

internal data class SidebarProfileChoice(val id: Int, val name: String, val colorHex: String, val avatarUrl: String?)

@Composable
internal fun Modifier.sidebarGlassSurface(
    shape: RoundedCornerShape,
    referenceScale: Float,
    gpuMaterial: SidebarGpuMaterial?,
    translucentFallback: Boolean,
    shadowOpacity: Float = 0.4f,
    backdropThumbnail: ImageBitmap? = null
): Modifier {
    val tint = Color(0xFF363638)
    val rim = Color.White.copy(alpha = 0.08f)
    val background = if (translucentFallback && backdropThumbnail != null) {
        Modifier.drawWithCache {
            val sourceSize = Size(backdropThumbnail.width.toFloat(), backdropThumbnail.height.toFloat())
            val scale = ContentScale.Crop.computeScaleFactor(sourceSize, size)
            val imageSize = IntSize(
                (sourceSize.width * scale.scaleX).roundToInt(),
                (sourceSize.height * scale.scaleY).roundToInt()
            )
            val imageOffset = IntOffset(
                ((size.width - imageSize.width) / 2f).roundToInt(),
                ((size.height - imageSize.height) / 2f).roundToInt()
            )
            onDrawBehind {
                drawImage(backdropThumbnail, dstOffset = imageOffset, dstSize = imageSize, filterQuality = FilterQuality.Low)
                drawRect(tint, alpha = 0.74f)
            }
        }
    } else {
        Modifier.background(tint.copy(alpha = if (translucentFallback) 0.95f else 1f), shape)
    }
    return this
        .shadow((48 * referenceScale).dp, shape, clip = false,
            ambientColor = Color.Black.copy(alpha = shadowOpacity), spotColor = Color.Black.copy(alpha = shadowOpacity))
        .clip(shape)
        .then(background)
        .sidebarGpuBackdrop(gpuMaterial)
        .border((referenceScale).dp, rim, shape)
}

/** The same material node is retained while its container changes geometry. */
@Composable
internal fun SidebarMorphSurface(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape,
    referenceScale: Float,
    opacity: Float,
    scale: Float,
    material: SidebarGpuMaterial?,
    translucentFallback: Boolean = false,
    backdropThumbnail: ImageBitmap? = null
) {
    Box(
        modifier = modifier
            .graphicsLayer {
                alpha = opacity.coerceIn(0f, 1f)
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin.Center
            }
            .sidebarGlassSurface(shape, referenceScale, material, translucentFallback, backdropThumbnail = backdropThumbnail)
    )
}

/** Shared material surface is owned by the scaffold. List and compact title
 * have independent synchronized opacity and scale, following the reference states. */
@Composable
internal fun ModernSidebarBlurPanel(
    drawerItems: List<DrawerItem>,
    selectedDrawerRoute: String?,
    keepSidebarFocusDuringCollapse: Boolean,
    sidebarExpandProgress: Float,
    listScale: Float,
    listOffset: Float,
    referenceScale: Float,
    drawerItemFocusRequesters: Map<String, FocusRequester>,
    profileHeaderFocusRequester: FocusRequester,
    onDrawerItemFocused: (Int) -> Unit,
    onDrawerItemClick: (String) -> Unit,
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
    val reveal = p
    val avatarScale = 1.5f - 0.5f * p
    val startPivot = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else 0f
    val activeRoute = if (profileFocused) null else focusedRoute ?: selectedDrawerRoute

    Box(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .offset(x = ((29f + listOffset) * referenceScale).dp, y = ((24f + listOffset) * referenceScale).dp)
                .width(((358f * listScale - listOffset - 58f).coerceAtLeast(1f) * referenceScale).dp)
                .height((60 * referenceScale).dp)
                .graphicsLayer { alpha = reveal },
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showProfileSelector && activeProfileName.isNotEmpty()) {
                GlassProfileItem(
                    profileName = activeProfileName,
                    profileColorHex = activeProfileColorHex,
                    profileAvatarImageUrl = activeProfileAvatarImageUrl,
                    referenceScale = referenceScale,
                    avatarScale = avatarScale,
                    focusEnabled = focusEnabled,
                    onFocusChanged = {
                        profileFocused = it
                        if (it) onDrawerItemFocused(drawerItems.size)
                    },
                    onClick = onSwitchProfile,
                    modifier = Modifier.weight(1f).focusRequester(profileHeaderFocusRequester)
                )
            } else if (activeProfileName.isNotEmpty()) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    ProfileAvatarCircle(name = activeProfileName, colorHex = activeProfileColorHex, size = (50 * referenceScale).dp, avatarImageUrl = activeProfileAvatarImageUrl, imageCrossfade = false, modifier = Modifier.graphicsLayer { scaleX = avatarScale; scaleY = avatarScale })
                    Spacer(Modifier.width((12 * referenceScale).dp))
                    SidebarProfileLabel(
                        name = activeProfileName,
                        referenceScale = referenceScale,
                        modifier = Modifier.weight(1f)
                    )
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
            Spacer(Modifier.width((10 * referenceScale).dp))
            if (!profileFocused) SidebarClock(referenceScale)
        }
        drawerItems.forEachIndexed { index, item ->
            key(item.route) {
                val rowY = listOffset + 82f + (54f + index * 76f) * listScale
                val highlighted = activeRoute == item.route
                GlassNavigationItem(
                    label = item.label,
                    iconRes = item.iconRes,
                    icon = item.icon,
                    referenceScale = referenceScale,
                    selected = selectedDrawerRoute == item.route,
                    highlighted = highlighted,
                    focusEnabled = focusEnabled,
                    onFocusChanged = { focused ->
                        if (focused) {
                            focusedRoute = item.route
                            onDrawerItemFocused(index)
                        } else if (focusedRoute == item.route) {
                            focusedRoute = null
                        }
                    },
                    onClick = { if (focusEnabled) onDrawerItemClick(item.route) },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .wrapContentSize(Alignment.TopStart, unbounded = true)
                        .offset(x = ((listOffset + 19f) * referenceScale).dp, y = (rowY * referenceScale).dp)
                        .width((320f * referenceScale).dp)
                        .graphicsLayer {
                            alpha = reveal
                            scaleX = listScale
                            scaleY = listScale
                            transformOrigin = TransformOrigin(startPivot, 0f)
                        }
                        .focusRequester(drawerItemFocusRequesters.getValue(item.route))
                )
            }
        }
    }
}

/** Measure exactly the same style and rounded pixel geometry that the Row uses. */
@Composable
internal fun sidebarCompactTextStyle(referenceScale: Float, switchingProfile: Boolean = false): TextStyle =
    LocalTextStyle.current.copy(
        fontSize = ((if (switchingProfile) 25f else 29f) * referenceScale).sp,
        fontWeight = if (switchingProfile) FontWeight.Medium else FontWeight.Bold,
        letterSpacing = ((if (switchingProfile) .15f else .4f) * referenceScale).sp,
        lineHeight = ((if (switchingProfile) 30f else 36f) * referenceScale).sp
    )

@Composable
internal fun sidebarCompactWidth(label: String, referenceScale: Float, switchingProfile: Boolean = false): Float {
    val style = sidebarCompactTextStyle(referenceScale, switchingProfile)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(label, referenceScale, style, measurer, density) {
        val textWidth = measurer.measure(label, style = style, maxLines = 1, softWrap = false).size.width
        with(density) {
            val chromePx = listOf(5f, 50f, 10f, 24f).sumOf { (it * referenceScale).dp.roundToPx() }
            // Protect against rounding when the animated DP width is laid out.
            (textWidth + chromePx + 2).toDp().value / referenceScale
        }
    }
}

/** Compact content uses the same glass background as the expanded list. */
@Composable
internal fun SidebarCompactContent(
    item: DrawerItem,
    referenceScale: Float,
    opacity: Float,
    contentFade: Float,
    scale: Float,
    pivotX: Float,
    pivotY: Float,
    modifier: Modifier = Modifier,
    interactive: Boolean,
    circleProgress: Float = 0f,
    onTextLayout: (TextLayoutResult) -> Unit = {},
    onExpand: () -> Unit
) {
    val endPadding = lerpFloat(24f, 5f, circleProgress.coerceIn(0f, 1f))
    Row(
        modifier = modifier
            .height((SIDEBAR_COMPACT_HEIGHT * referenceScale).dp)
            .graphicsLayer {
                alpha = opacity.coerceIn(0f, 1f)
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(pivotX, pivotY)
            }
            .focusProperties { canFocus = false }
            .clickable(enabled = interactive && opacity > 0.95f, onClick = onExpand)
            .semantics { if (contentFade <= 0f && opacity > 0.95f) contentDescription = item.label }
            .padding(start = (5 * referenceScale).dp, end = (endPadding * referenceScale).dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size((50 * referenceScale).dp)
                .background(Color.White.copy(alpha = 0.20f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (item.icon != null) {
                Icon(imageVector = item.icon, contentDescription = null, tint = Color.White,
                    modifier = Modifier.size((34 * referenceScale).dp))
            } else if (item.iconRes != null) {
                Icon(painter = rememberRawSvgPainter(item.iconRes), contentDescription = null,
                    tint = Color.White, modifier = Modifier.size((34 * referenceScale).dp))
            }
        }
        if (contentFade > 0f) {
            Spacer(Modifier.width((10 * referenceScale).dp))
            Text(
                text = item.label,
                color = if (item.route == "profilePicker") Color.White.copy(alpha = .5f) else Color.White,
                style = sidebarCompactTextStyle(referenceScale, item.route == "profilePicker"),
                onTextLayout = onTextLayout,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).graphicsLayer {
                    alpha = contentFade.coerceIn(0f, 1f)
                }
            )
        }
    }
}

@Composable
internal fun BoxScope.SidebarPillChevron(
    referenceScale: Float,
    pillOpacity: Float,
    expansionProgress: Float,
    circleProgress: Float,
    modifier: Modifier = Modifier
) {
    val opacity = pillOpacity.coerceIn(0f, 1f) * (1f - circleProgress.coerceIn(0f, 1f))
    if (opacity <= .001f) return

    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val towardContent = if (rtl) -1f else 1f
    val color = NuvioTheme.colors.TextPrimary
    val width = 14f
    val height = 26f
    Canvas(
        modifier = modifier
            .align(Alignment.TopStart)
            .offset(
                x = ((SIDEBAR_PILL_INSET - width - 6f) * referenceScale).dp,
                y = ((SIDEBAR_PILL_INSET + (SIDEBAR_COMPACT_HEIGHT - height) / 2f) * referenceScale).dp
            )
            .size(width = (width * referenceScale).dp, height = (height * referenceScale).dp)
            .graphicsLayer {
                alpha = opacity
                translationX = (10f * referenceScale).dp.toPx() * expansionProgress.coerceIn(0f, 1f) * towardContent
            }
    ) {
        val endX = size.width * (if (rtl) .26f else .74f)
        val pointX = size.width - endX
        val chevron = Path().apply {
            moveTo(endX, size.height * .12f)
            lineTo(pointX, center.y)
            lineTo(endX, size.height * .88f)
        }
        drawPath(
            path = chevron,
            color = color,
            style = Stroke(width = (2.4f * referenceScale).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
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
        color = Color.White.copy(alpha = 0.30f),
        fontSize = (23 * referenceScale).sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1
    )
}

@Composable
private fun rememberSidebarAccentInk(gradient: List<Color>): Color = remember(gradient) {
    val darkest = gradient.minOf { it.luminance() }
    val lightest = gradient.maxOf { it.luminance() }
    val blackContrast = (darkest + 0.05f) / 0.05f
    val whiteContrast = 1.05f / (lightest + 0.05f)
    if (blackContrast >= whiteContrast) Color.Black else Color.White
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
    var hasRowFocus by remember { mutableStateOf(false) }
    val active = (highlighted || hasRowFocus) && focusEnabled
    val useAccent = active && NuvioTheme.currentTheme != AppTheme.WHITE
    val palette = NuvioTheme.palette
    val rowBackground = when {
        active -> GlassFocusedColor
        selected -> GlassSelectedColor
        else -> Color.Transparent
    }
    val accentInk = rememberSidebarAccentInk(palette.accentGradient)
    val rowInk = when {
        useAccent -> accentInk
        active -> GlassFocusedInk
        else -> GlassIdleInk
    }
    val rowDisc = when {
        useAccent -> accentInk.copy(alpha = 0.12f)
        active -> Color(0xFFD1D1D6)
        else -> Color.White.copy(alpha = 0.10f)
    }
    val capsuleBackground = if (useAccent) {
        Modifier.background(palette.accentBrush(), shape)
    } else {
        Modifier.background(rowBackground, shape)
    }
    // Use a stable 336-unit focus slot and paint the actual capsule ourselves.
    // The idle 320-unit row is inset by 8 on each side; content stays aligned.
    val horizontalInset = (if (active) 0f else 8f) * referenceScale
    Card(
        onClick = onClick,
        modifier = modifier
            .height((66 * referenceScale).dp)
            .onFocusChanged {
                hasRowFocus = it.isFocused || it.hasFocus
                onFocusChanged(hasRowFocus)
            }
            .focusProperties { canFocus = focusEnabled },
        colors = CardDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = Color.Transparent,
            pressedContainerColor = Color.Transparent
        ),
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
                .height((66 * referenceScale).dp)
                .semantics {
                    contentDescription = label
                    role = Role.Tab
                    this.selected = selected
                }
                .padding(horizontal = horizontalInset.dp)
                .then(capsuleBackground)
                .padding(start = ((if (active) 8f else 0f) * referenceScale).dp,
                    end = ((if (active) 24f else 16f) * referenceScale).dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size((66 * referenceScale).dp),
                contentAlignment = Alignment.Center
            ) {
                Box(modifier = Modifier.size((44 * referenceScale).dp).background(rowDisc, CircleShape), contentAlignment = Alignment.Center) {
                if (icon != null) {
                    Icon(imageVector = icon, contentDescription = null, tint = rowInk, modifier = Modifier.size((26 * referenceScale).dp))
                } else if (iconRes != null) {
                    Icon(painter = rememberRawSvgPainter(iconRes), contentDescription = null, tint = rowInk, modifier = Modifier.size((26 * referenceScale).dp))
                }
                }
            }
            Spacer(Modifier.width((2 * referenceScale).dp))
            Text(
                text = label,
                color = rowInk,
                fontSize = (25 * referenceScale).sp,
                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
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
    avatarScale: Float,
    focusEnabled: Boolean,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val focusBrush = NuvioTheme.focusRing.brush()
    val focusAmount by animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = tween(if (focused) 85 else 230),
        label = "glassAvatarFocus"
    )
    Card(
        onClick = onClick,
        modifier = modifier.height((60 * referenceScale).dp)
            .onFocusChanged {
                focused = it.hasFocus
                onFocusChanged(it.hasFocus)
            }
            .focusProperties { canFocus = focusEnabled },
        colors = CardDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = Color.Transparent,
            pressedContainerColor = Color.Transparent
        ),
        border = CardDefaults.border(border = androidx.tv.material3.Border.None, focusedBorder = androidx.tv.material3.Border.None),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
        shape = CardDefaults.shape(shape = RoundedCornerShape(50))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height((60 * referenceScale).dp)
                .semantics { contentDescription = profileName; role = Role.Button },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size((58 * referenceScale).dp)
                    .graphicsLayer {
                        scaleX = avatarScale
                        scaleY = avatarScale
                    },
                contentAlignment = Alignment.Center
            ) {
                ProfileAvatarCircle(
                    name = profileName, colorHex = profileColorHex,
                    size = (50 * referenceScale).dp,
                    avatarImageUrl = profileAvatarImageUrl, imageCrossfade = false
                )
                // Separate ring, entirely outside the 50-unit image. Its outer
                // diameter is 58, so zoom never magnifies the border thickness.
                Canvas(Modifier.fillMaxSize()) {
                    val ringWidth = 4f * referenceScale.dp.toPx()
                    drawCircle(
                        brush = focusBrush,
                        radius = size.minDimension / 2f - ringWidth / 2f,
                        alpha = focusAmount.coerceIn(0f, 1f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(ringWidth)
                    )
                }
            }
            Spacer(Modifier.width((8 * referenceScale).dp))
            SidebarProfileLabel(
                name = profileName,
                referenceScale = referenceScale,
                modifier = Modifier.weight(1f),
                focused = focused
            )
        }
    }
}

@Composable
private fun SidebarProfileLabel(
    name: String,
    referenceScale: Float,
    modifier: Modifier = Modifier,
    focused: Boolean = false
) {
    val textAlignment = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Text(
            text = name,
            color = GlassIdleInk,
            fontSize = (25 * referenceScale).sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = textAlignment,
            modifier = Modifier.fillMaxWidth()
        )
        if (focused) {
            Text(
                text = stringResource(R.string.sidebar_switch_profile),
                color = Color.White.copy(alpha = 0.65f),
                fontSize = (21 * referenceScale).sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = textAlignment,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Membership.tier?.let { tier ->
                SidebarMemberBadge(tier, referenceScale)
            }
        }
    }
}

@Composable
private fun SidebarMemberBadge(tier: MemberTier, referenceScale: Float) {
    val badge = remember(tier) { tier.badgeStyle() }
    var size by remember(tier) { mutableStateOf(IntSize.Zero) }
    val brush = rememberMemberBadgeGradientBrush(badge, size)
    Text(
        text = badge.label,
        style = TextStyle(
            brush = brush,
            fontSize = (19 * referenceScale).sp,
            lineHeight = (23 * referenceScale).sp,
            fontWeight = FontWeight.SemiBold,
            textDirection = TextDirection.Ltr
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.onSizeChanged { size = it }
    )
}

/** A second content state of the same glass surface; no new account system. */
// Reference default text tier: 160 avatar, +20 focus zoom, 16 column gap,
// 58 row gap, 24 border, 48 radius; active badge 36 with a 16 glyph.
internal fun sidebarProfileGridWidth(count: Int): Float = 48f + 160f * minOf(count.coerceAtLeast(1), 2) +
    16f * (minOf(count.coerceAtLeast(1), 2) - 1)
internal fun sidebarProfileGridHeight(count: Int): Float {
    val rows = (count.coerceAtLeast(1) + 1) / 2
    return 24f + 160f * rows + 68f + 58f * (rows - 1)
}

internal fun Modifier.sidebarProfileNavigation(
    enabled: Boolean,
    busy: Boolean,
    rtl: Boolean,
    moveFocus: (FocusDirection) -> Boolean,
    returnToMenu: (KeyEvent) -> Unit
): Modifier = onPreviewKeyEvent { event ->
    if (!enabled || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    val direction = when (event.key) {
        Key.DirectionLeft -> FocusDirection.Left
        Key.DirectionRight -> FocusDirection.Right
        Key.DirectionDown -> FocusDirection.Down
        Key.DirectionUp -> FocusDirection.Up
        else -> return@onPreviewKeyEvent false
    }
    val towardMenu = if (rtl) FocusDirection.Right else FocusDirection.Left
    if (!busy && !moveFocus(direction) && (direction == towardMenu || direction == FocusDirection.Up)) {
        returnToMenu(event)
    }
    true
}

@Composable
internal fun SidebarProfilePicker(
    profiles: List<SidebarProfileChoice>,
    activeId: Int,
    referenceScale: Float,
    opacity: Float,
    enabled: Boolean,
    interactive: Boolean = enabled,
    switching: Boolean,
    focusRequester: FocusRequester,
    switchingProfileId: Int? = null,
    onGridFocusChanged: (Boolean) -> Unit = {},
    onChoose: (Int) -> Unit,
    onAddProfile: () -> Unit
) {
    val entries = if (profiles.size < 6) profiles.map { it as SidebarProfileChoice? } + listOf(null) else profiles
    val initialFocusIndex = entries.indexOfFirst { it?.id == activeId }.coerceAtLeast(0)
    val requesters = remember(entries.map { it?.id }, initialFocusIndex, focusRequester) {
        entries.mapIndexed { index, _ -> if (index == initialFocusIndex) focusRequester else FocusRequester() }
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(
        Modifier.fillMaxSize().onFocusChanged { onGridFocusChanged(it.hasFocus) }
            .focusGroup().padding(horizontal = (24 * referenceScale).dp, vertical = (24 * referenceScale).dp),
        verticalArrangement = Arrangement.spacedBy((18 * referenceScale).dp)
    ) {
        entries.chunked(2).forEachIndexed { row, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy((16 * referenceScale).dp)) {
                pair.forEachIndexed { column, profile ->
                    val index = row * 2 + column
                    key(profile?.id ?: -1) {
                        var focused by remember { mutableStateOf(false) }
                        val zoom by animateFloatAsState(
                            targetValue = if (focused) 1.08f else 1f,
                            animationSpec = NuvioMotion.focusSpring(), label = "profileAvatarZoom"
                        )
                        val previous = if (column == 1) requesters[index - 1] else FocusRequester.Cancel
                        val next = if (column == 0 && index + 1 < entries.size) requesters[index + 1] else FocusRequester.Cancel
                        Box(
                            modifier = Modifier.width((160 * referenceScale).dp).height((200 * referenceScale).dp)
                                .focusRequester(requesters[index])
                                .onFocusChanged { focused = it.hasFocus }
                                .focusProperties {
                                    canFocus = enabled
                                    left = if (rtl) next else previous
                                    right = if (rtl) previous else next
                                    up = requesters.getOrNull(index - 2) ?: FocusRequester.Cancel
                                    down = requesters.getOrNull(index + 2) ?: FocusRequester.Cancel
                                }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    enabled = enabled
                                ) {
                                    if (interactive && !switching) {
                                        if (profile == null) onAddProfile() else onChoose(profile.id)
                                    }
                                }
                        ) {
                            Column(
                                Modifier.fillMaxSize().then(if (opacity >= 1f) Modifier else Modifier.graphicsLayer {
                                    alpha = opacity.coerceIn(0f, 1f)
                                    compositingStrategy = CompositingStrategy.ModulateAlpha
                                })
                                    .semantics { selected = profile?.id == activeId },
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(Modifier.size((160 * referenceScale).dp)
                                    .graphicsLayer { scaleX = zoom; scaleY = zoom },
                                    contentAlignment = Alignment.Center) {
                                    if (profile == null) {
                                        Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.20f), CircleShape),
                                            contentAlignment = Alignment.Center) {
                                            Canvas(Modifier.size((160f / 3f * referenceScale).dp)) {
                                                val stroke = size.width * .1167f
                                                val center = size.width / 2f
                                                val inset = stroke / 2f
                                                drawLine(Color.White, Offset(inset, center), Offset(size.width - inset, center), stroke, StrokeCap.Round)
                                                drawLine(Color.White, Offset(center, inset), Offset(center, size.height - inset), stroke, StrokeCap.Round)
                                            }
                                        }
                                    } else {
                                        ProfileAvatarCircle(name = profile.name, colorHex = profile.colorHex,
                                            size = (160 * referenceScale).dp, avatarImageUrl = profile.avatarUrl, imageCrossfade = false)
                                        if (profile.id == activeId) {
                                            val palette = NuvioTheme.palette
                                            val badgeBrush = remember(palette) { palette.accentBrush() }
                                            val checkColor = rememberSidebarAccentInk(palette.accentGradient)
                                            Box(
                                                modifier = Modifier.align(Alignment.TopEnd)
                                                    .size((36 * referenceScale).dp)
                                                    .background(badgeBrush, CircleShape),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text("✓", color = checkColor, fontSize = (16 * referenceScale).sp)
                                            }
                                        }
                                        if (profile.id == switchingProfileId) {
                                            Box(
                                                Modifier.fillMaxSize().background(Color.Black.copy(alpha = .5f), CircleShape),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size((48 * referenceScale).dp),
                                                    color = Color.White,
                                                    strokeWidth = (5 * referenceScale).dp
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height((10 * referenceScale).dp))
                                Text(profile?.name ?: stringResource(R.string.profile_add),
                                    color = if (focused) Color.White else Color.White.copy(alpha = 0.5f),
                                    fontSize = (23 * referenceScale).sp,
                                    fontWeight = FontWeight.Medium,
                                    style = LocalTextStyle.current.copy(shadow = if (focused) Shadow(
                                        color = Color.Black.copy(alpha = .4f),
                                        offset = Offset(0f, with(LocalDensity.current) { (4f * referenceScale).dp.toPx() }),
                                        blurRadius = with(LocalDensity.current) { (4f * referenceScale).dp.toPx() }
                                    ) else null),
                                    letterSpacing = (-.1f * referenceScale).sp,
                                    lineHeight = (30f * referenceScale).sp,
                                    textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}
