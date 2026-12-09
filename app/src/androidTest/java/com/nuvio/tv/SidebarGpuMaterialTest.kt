package com.nuvio.tv

import android.os.Build
import androidx.tv.material3.MaterialTheme
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.foundation.focusable
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.data.remote.supabase.AvatarCatalogItem
import com.nuvio.tv.domain.model.AppTheme
import com.nuvio.tv.domain.model.MemberAccess
import com.nuvio.tv.domain.model.MemberTier
import com.nuvio.tv.sidebar.render.SidebarGpuMaterial
import com.nuvio.tv.sidebar.render.rememberSidebarGpuMaterial
import com.nuvio.tv.sidebar.render.sidebarGpuBackdrop
import com.nuvio.tv.sidebar.render.sidebarGpuSource
import com.nuvio.tv.ui.membership.LocalMemberAccess
import com.nuvio.tv.ui.screens.profile.CreateProfileOverlay
import com.nuvio.tv.ui.screens.settings.LayoutSettingsEvent
import com.nuvio.tv.ui.screens.settings.LayoutSettingsUiState
import com.nuvio.tv.ui.screens.settings.LayoutSidebarSection
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SidebarGpuMaterialTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun expandedSidebarUsesMembershipBadgeAndSelectedThemeIndependently() {
        val access = mutableStateOf(MemberAccess.None)
        val theme = mutableStateOf(AppTheme.WHITE)
        val direction = mutableStateOf(LayoutDirection.Rtl)
        val homeFocus = FocusRequester()
        val profileFocus = FocusRequester()
        compose.setContent {
            NuvioTheme(appTheme = theme.value) {
                CompositionLocalProvider(
                    LocalMemberAccess provides access.value,
                    LocalLayoutDirection provides direction.value
                ) {
                    ModernSidebarBlurPanel(
                        drawerItems = listOf(DrawerItem("home", "Home", icon = Icons.Default.Home)),
                        selectedDrawerRoute = "home",
                        keepSidebarFocusDuringCollapse = true,
                        sidebarExpandProgress = 1f,
                        listScale = 1f,
                        listOffset = 0f,
                        referenceScale = 0.55f,
                        drawerItemFocusRequesters = mapOf("home" to homeFocus),
                        profileHeaderFocusRequester = profileFocus,
                        onDrawerItemFocused = {},
                        onDrawerItemClick = {},
                        activeProfileName = "Profile",
                        activeProfileColorHex = "#345789",
                        activeProfileAvatarImageUrl = null,
                        showProfileSelector = true,
                        onSwitchProfile = {}
                    )
                }
            }
        }
        compose.onNodeWithText("Supporter").assertDoesNotExist()
        compose.onNodeWithText("Supporter+").assertDoesNotExist()

        fun focusedFill(): Triple<Color, Color, Color> {
            val pixels = compose.onNodeWithContentDescription("Home", useUnmergedTree = true)
                .captureToImage().toPixelMap()
            val sampleY = pixels.height / 5
            return Triple(
                pixels[pixels.width * 22 / 100, sampleY],
                pixels[pixels.width / 2, sampleY],
                pixels[pixels.width * 78 / 100, sampleY]
            )
        }

        val (whiteLeft, whiteCenter, whiteRight) = focusedFill()
        assertEquals(whiteCenter, whiteLeft)
        assertEquals(whiteCenter, whiteRight)
        assertTrue(whiteCenter.red > .89f && whiteCenter.green > .89f && whiteCenter.blue > .89f)

        compose.runOnIdle {
            access.value = MemberAccess.preview(MemberTier.SUPPORTER)
            theme.value = AppTheme.GOLD
            homeFocus.requestFocus()
        }
        compose.onNodeWithText("Supporter").assertExists()
        val (goldLeft, goldCenter, goldRight) = focusedFill()
        assertEquals(goldCenter, goldLeft)
        assertTrue(goldCenter.blue > .89f)
        assertTrue(goldRight.red - goldRight.blue > .04f)

        compose.runOnIdle {
            access.value = MemberAccess.preview(MemberTier.SUPPORTER_PLUS)
            theme.value = AppTheme.ARCTIC_BLUE
        }
        val badgeLayout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Supporter+", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(badgeLayout) }
        assertEquals(ResolvedTextDirection.Ltr, badgeLayout.single().getParagraphDirection(0))
        val (blueLeft, blueCenter, blueRight) = focusedFill()
        assertEquals(blueCenter, blueLeft)
        assertTrue(blueRight.blue - blueRight.red > .04f)

        compose.runOnIdle { direction.value = LayoutDirection.Ltr }
        val (ltrLeft, ltrCenter, ltrRight) = focusedFill()
        assertEquals(ltrCenter, ltrRight)
        assertTrue(ltrLeft.blue - ltrLeft.red > .04f)

        compose.runOnIdle { profileFocus.requestFocus() }
        compose.onNodeWithText("Supporter+").assertDoesNotExist()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(context.getString(R.string.sidebar_switch_profile)).assertExists()
    }

    @Test(timeout = 5_000L)
    fun focusHandoffStopsWhenEveryTargetRejectsFocus() {
        val frameClock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(0L)
        }
        var attempts = 0
        runBlocking(frameClock) {
            assertFalse(requestSidebarFocus { attempts++; false })
        }
        assertEquals(15, attempts)
    }

    @Test fun pageRequesterCanReturnFocusWithoutAContentFocusGroup() {
        val page = FocusRequester()
        val menu = FocusRequester()
        compose.setContent {
            Column {
                Box(Modifier.focusRequester(page)) {
                    Box(Modifier.size(40.dp).focusable().testTag("pageItem"))
                }
                Box(Modifier.size(40.dp).focusRequester(menu).focusable().testTag("menu"))
            }
        }
        compose.runOnIdle { assertTrue(menu.requestFocus()) }
        compose.onNodeWithTag("menu").assertIsFocused()
        compose.runOnIdle { assertTrue(page.requestFocus()) }
        compose.onNodeWithTag("pageItem").assertIsFocused()
    }

    @Test fun compactLabelFitsEnglishBosnianArabicAndLongTranslations() {
        val label = mutableStateOf("Switch Profile")
        val rtl = mutableStateOf(false)
        var overflow = true
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides
                    if (rtl.value) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    val scale = .5f
                    val switching = label.value.contains("Profile", ignoreCase = true) ||
                        label.value.contains("profil", ignoreCase = true) ||
                        label.value.contains("ملف")
                    val width = sidebarCompactWidth(label.value, scale, switching)
                    SidebarCompactContent(
                        item = DrawerItem(if (switching) "profilePicker" else "test", label.value),
                        referenceScale = scale,
                        opacity = 1f, contentFade = 1f, scale = 1f,
                        pivotX = if (rtl.value) 1f else 0f, pivotY = .5f,
                        modifier = Modifier.width((width * scale).dp),
                        interactive = false,
                        onTextLayout = { overflow = it.hasVisualOverflow },
                        onExpand = {}
                    )
                }
            }
        }
        for ((text, rightToLeft) in listOf(
            "Switch Profile" to false, "Calendar" to false, "Settings" to false,
            "Početna" to false, "Otkrij" to false, "Postavke" to false,
            "Biblioteka" to false, "Promijeni profil" to false,
            "Benutzerprofil wechseln" to false, "تبديل ملف التعريف" to true,
            "المكتبة" to true
        )) {
            compose.runOnIdle { label.value = text; rtl.value = rightToLeft }
            compose.waitForIdle()
            compose.runOnIdle { assertTrue("Label must fit: $text", !overflow) }
        }
    }

    @Test fun referenceGeometryFitsBothPillAndExpandedEndpoints() {
        assertEquals(180f, sidebarReferenceWidth(0f, 1f, 180f), .001f)
        assertEquals(269f, sidebarReferenceWidth(.5f, .5f, 180f), .001f)
        assertEquals(358f, sidebarReferenceWidth(1f, 0f, 180f), .001f)
        assertEquals(250f, sidebarReferenceWidth(0f, 0f, 180f), .001f)
        assertEquals(440f, sidebarReferenceWidth(0f, 1f, 440f), .001f)
        assertEquals(384f, sidebarProfileGridWidth(4), .001f)
        assertEquals(470f, sidebarProfileGridHeight(4), .001f)
        assertEquals(688f, sidebarProfileGridHeight(6), .001f)
    }

    @Test fun compactIndicatorBecomesAVisibleCircleAndRestoresItsTitle() {
        val circle = mutableStateOf(false)
        val rtl = mutableStateOf(false)
        var opened = false
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides
                    if (rtl.value) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    val progress = if (circle.value) 1f else 0f
                    val width = sidebarCompactIndicatorWidth(180f, progress)
                    Box {
                        SidebarCompactContent(
                            item = DrawerItem("home", "Home", icon = Icons.Default.Home),
                            referenceScale = 1f,
                            opacity = 1f,
                            contentFade = 1f - progress,
                            circleProgress = progress,
                            scale = 1f,
                            pivotX = if (rtl.value) 1f else 0f,
                            pivotY = .5f,
                            modifier = Modifier.width(width.dp).testTag("indicator"),
                            interactive = true,
                            onExpand = { opened = true }
                        )
                    }
                }
            }
        }

        val indicator = compose.onNodeWithTag("indicator")
        val title = compose.onNodeWithText("Home")
        title.assertExists()
        for (rightToLeft in listOf(false, true)) {
            compose.runOnIdle {
                circle.value = true
                rtl.value = rightToLeft
            }
            val bounds = indicator.getUnclippedBoundsInRoot()
            val width = (bounds.right - bounds.left).value
            val height = (bounds.bottom - bounds.top).value
            assertEquals(SIDEBAR_COMPACT_HEIGHT, width, 1f)
            assertEquals(height, width, 1f)
            title.assertDoesNotExist()
            compose.onNodeWithContentDescription("Home").performSemanticsAction(SemanticsActions.OnClick)
            compose.runOnIdle {
                assertTrue(opened)
                opened = false
                circle.value = false
            }
            title.assertExists()
            val expandedBounds = indicator.getUnclippedBoundsInRoot()
            assertEquals(180f, (expandedBounds.right - expandedBounds.left).value, 1f)
        }
    }

    @Test fun standaloneProfileFormSubmitsTheEnteredNameAndChosenAvatar() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val avatar = AvatarCatalogItem("one", "First avatar", "", "anime", 0)
        var submittedName: String? = null
        var submittedAvatar: String? = null
        compose.setContent {
            NuvioTheme {
                CreateProfileOverlay(
                    profiles = emptyList(),
                    avatarCatalog = listOf(avatar),
                    isCreating = false,
                    onDismiss = {},
                    onCreateProfile = { name, _, avatarId, _, _ ->
                        submittedName = name
                        submittedAvatar = avatarId
                    }
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.profile_create_title)).assertExists()
        compose.onNode(hasSetTextAction()).assertIsFocused().performTextReplacement("Guest")
        compose.onNodeWithContentDescription(avatar.displayName).performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText(context.getString(R.string.profile_create_btn))
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertEquals("Guest", submittedName)
            assertEquals(avatar.id, submittedAvatar)
        }
    }

    @Test fun pickerRetainsFocusDuringReturnWithoutInvokingProfileAction() {
        val pickerFocus = FocusRequester()
        val headerFocus = FocusRequester()
        val returning = mutableStateOf(false)
        val menuVisible = mutableStateOf(false)
        var clicked = false
        compose.setContent {
            Box(Modifier.size(300.dp)) {
                if (menuVisible.value) {
                    Box(Modifier.size(40.dp).focusRequester(headerFocus)
                        .focusable().testTag("profileHeader"))
                }
                SidebarProfilePicker(
                    profiles = listOf(SidebarProfileChoice(1, "Test", "#FF0000", null)),
                    activeId = 1, referenceScale = .5f, opacity = if (returning.value) 0f else 1f,
                    enabled = true, interactive = !returning.value, switching = false,
                    focusRequester = pickerFocus,
                    onChoose = { clicked = true }, onAddProfile = { clicked = true }
                )
            }
        }
        compose.runOnIdle { assertTrue(pickerFocus.requestFocus()) }
        compose.runOnIdle { returning.value = true; menuVisible.value = true }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(headerFocus.requestFocus()); assertTrue(!clicked) }
        compose.onNodeWithTag("profileHeader").assertIsFocused()
    }

    @Test fun pickerFocusStartsOnTheActiveProfile() {
        val pickerFocus = FocusRequester()
        compose.setContent {
            Box(Modifier.size(300.dp)) {
                SidebarProfilePicker(
                    profiles = listOf(
                        SidebarProfileChoice(1, "First profile", "#FF0000", null),
                        SidebarProfileChoice(2, "Active profile", "#0000FF", null)
                    ),
                    activeId = 2, referenceScale = .5f, opacity = 1f,
                    enabled = true, switching = false, focusRequester = pickerFocus,
                    onChoose = {}, onAddProfile = {}
                )
            }
        }

        compose.runOnIdle { assertTrue(pickerFocus.requestFocus()) }
        compose.onNodeWithText("Active profile").assertIsFocused()
        compose.onNodeWithText("First profile").assertIsNotFocused()
    }

    @Test fun profileGridReturnsAtTheMenuEdgeForBothLayoutDirections() {
        val layoutDirection = mutableStateOf(LayoutDirection.Ltr)
        val pickerFocus = FocusRequester()
        var returns = 0
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalLayoutDirection provides layoutDirection.value) {
                    val focusManager = LocalFocusManager.current
                    Box(
                        Modifier.size(300.dp).sidebarProfileNavigation(
                            enabled = true,
                            busy = false,
                            rtl = layoutDirection.value == LayoutDirection.Rtl,
                            moveFocus = focusManager::moveFocus,
                            returnToMenu = { returns++ }
                        )
                    ) {
                        SidebarProfilePicker(
                            profiles = listOf(
                                SidebarProfileChoice(1, "First profile", "#FF0000", null),
                                SidebarProfileChoice(2, "Second profile", "#0000FF", null)
                            ),
                            activeId = 1,
                            referenceScale = .5f,
                            opacity = 1f,
                            enabled = true,
                            switching = false,
                            focusRequester = pickerFocus,
                            onChoose = {},
                            onAddProfile = {}
                        )
                    }
                }
            }
        }

        val firstProfile = compose.onNodeWithText("First profile")
        val secondProfile = compose.onNodeWithText("Second profile")
        for (direction in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
            compose.runOnIdle {
                layoutDirection.value = direction
                returns = 0
            }
            compose.runOnIdle { assertTrue(pickerFocus.requestFocus()) }
            val towardMenu = if (direction == LayoutDirection.Rtl) Key.DirectionRight else Key.DirectionLeft
            val awayFromMenu = if (direction == LayoutDirection.Rtl) Key.DirectionLeft else Key.DirectionRight

            firstProfile.assertIsFocused().performKeyInput { pressKey(awayFromMenu) }
            secondProfile.assertIsFocused().performKeyInput { pressKey(awayFromMenu) }
            secondProfile.assertIsFocused().performKeyInput { pressKey(towardMenu) }
            firstProfile.assertIsFocused()
            compose.runOnIdle { assertEquals(0, returns) }

            firstProfile.performKeyInput { pressKey(towardMenu) }
            compose.runOnIdle { assertEquals(1, returns) }
        }
    }

    @Test fun chevronFollowsTheLabeledPillAndMirrorsWithTheLayout() {
        val layoutDirection = mutableStateOf(LayoutDirection.Ltr)
        val pillOpacity = mutableStateOf(1f)
        val circleProgress = mutableStateOf(0f)
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalLayoutDirection provides layoutDirection.value) {
                    Box(Modifier.size(220.dp, 140.dp).background(Color.Black).testTag("chevronCanvas")) {
                        SidebarPillChevron(
                            referenceScale = 1f,
                            pillOpacity = pillOpacity.value,
                            expansionProgress = 0f,
                            circleProgress = circleProgress.value,
                            modifier = Modifier.testTag("pillChevron")
                        )
                    }
                }
            }
        }

        val arrow = compose.onNodeWithTag("pillChevron")
        arrow.assertExists().assertHasNoClickAction()

        fun centerPointFacesRight(): Boolean {
            val pixels = compose.onNodeWithTag("chevronCanvas").captureToImage().toPixelMap()
            val strokeRows = (0 until pixels.height).mapNotNull { y ->
                val lit = (0 until pixels.width).filter { x -> pixels[x, y].red > .45f }
                if (lit.isEmpty()) null else lit.average()
            }
            assertTrue("Chevron stroke must be drawn inside the canvas", strokeRows.size >= 5)
            val tip = strokeRows[strokeRows.size / 2]
            val upperArm = strokeRows[strokeRows.size / 5]
            assertTrue("Chevron tip and arm must be separated", kotlin.math.abs(tip - upperArm) >= 1.0)
            return tip > upperArm
        }
        assertFalse(centerPointFacesRight())
        compose.runOnIdle { layoutDirection.value = LayoutDirection.Rtl }
        assertTrue(centerPointFacesRight())

        compose.runOnIdle { circleProgress.value = 1f }
        arrow.assertDoesNotExist()
        compose.runOnIdle {
            circleProgress.value = 0f
            pillOpacity.value = .4f
        }
        arrow.assertExists()
        compose.runOnIdle { pillOpacity.value = 0f }
        arrow.assertDoesNotExist()
    }

    @Test fun pendingProfileSwitchShowsProgressAndPreventsDuplicateSelection() {
        val switchingProfileId = mutableStateOf<Int?>(2)
        var selectedId: Int? = null
        val pickerFocus = FocusRequester()
        compose.setContent {
            Box(Modifier.size(300.dp)) {
                SidebarProfilePicker(
                    profiles = listOf(
                        SidebarProfileChoice(1, "Active profile", "#FF0000", null),
                        SidebarProfileChoice(2, "Other profile", "#0000FF", null)
                    ),
                    activeId = 1,
                    referenceScale = .5f,
                    opacity = 1f,
                    enabled = true,
                    switching = switchingProfileId.value != null,
                    switchingProfileId = switchingProfileId.value,
                    focusRequester = pickerFocus,
                    onChoose = { selectedId = it },
                    onAddProfile = {}
                )
            }
        }

        val progress = compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
            useUnmergedTree = true
        )
        val otherProfile = compose.onNodeWithText("Other profile")
        progress.assertExists()
        otherProfile.performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertNull(selectedId)
            switchingProfileId.value = null
        }

        progress.assertDoesNotExist()
        otherProfile.performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(2, selectedId) }
    }

    @Test fun profileBackGestureIsConsumedBeforeDestinationNavigation() {
        val guard = SidebarProfileBackGesture()
        val back = android.view.KeyEvent.KEYCODE_BACK
        var returns = 0
        val action = { returns++; Unit }
        assertTrue(guard.consume(android.view.KeyEvent(100L, 100L, android.view.KeyEvent.ACTION_DOWN, back, 0), action))
        assertTrue(guard.consume(android.view.KeyEvent(100L, 200L, android.view.KeyEvent.ACTION_DOWN, back, 1), action))
        assertEquals(0, returns)
        assertTrue(guard.consume(android.view.KeyEvent(100L, 250L, android.view.KeyEvent.ACTION_UP, back, 0), action))
        assertEquals(1, returns)
        assertTrue(!guard.consume(android.view.KeyEvent(300L, 300L, android.view.KeyEvent.ACTION_DOWN, back, 0), null))
        assertTrue(!guard.consume(android.view.KeyEvent(300L, 350L, android.view.KeyEvent.ACTION_UP, back, 0), null))
        assertEquals(1, returns)
        // If the overlay leaves composition during a gesture, still consume its release.
        assertTrue(guard.consume(android.view.KeyEvent(400L, 400L, android.view.KeyEvent.ACTION_DOWN, back, 0), action))
        assertTrue(guard.consume(android.view.KeyEvent(400L, 450L, android.view.KeyEvent.ACTION_UP, back, 0), null))
        assertEquals(1, returns)
    }

    @Test fun profileAvatarDoesNotReceiveRectangularFocusTint() {
        val profileFocus = FocusRequester()
        val otherFocus = FocusRequester()
        compose.setContent {
            MaterialTheme {
                Column {
                    Box(Modifier.size(24.dp).focusRequester(otherFocus).focusable())
                    Box(Modifier.size(200.dp).background(Color.Blue).testTag("profileColors")) {
                        SidebarProfilePicker(
                            profiles = listOf(SidebarProfileChoice(1, "T", "#FF0000", null)),
                            activeId = 1, referenceScale = .5f, opacity = 1f,
                            enabled = true, switching = false, focusRequester = profileFocus,
                            onChoose = {}, onAddProfile = {}
                        )
                    }
                }
            }
        }
        fun avatarPixel(): Color {
            compose.waitForIdle()
            val pixels = compose.onNodeWithTag("profileColors").captureToImage().toPixelMap()
            return pixels[(pixels.width * .18f).toInt(), (pixels.height * .26f).toInt()]
        }
        compose.runOnIdle { assertTrue(otherFocus.requestFocus()) }
        val normal = avatarPixel()
        assertTrue("Avatar should retain source red: $normal", normal.red > .95f && normal.green < .05f && normal.blue < .05f)
        compose.runOnIdle { assertTrue(profileFocus.requestFocus()) }
        val focused = avatarPixel()
        assertEquals(normal.red, focused.red, .02f)
        assertEquals(normal.green, focused.green, .02f)
        assertEquals(normal.blue, focused.blue, .02f)
    }

    @Test fun closingKeyDoesNotLeakRepeatOrReleaseToContent() {
        val guard = SidebarCloseKeyGuard()
        val key = android.view.KeyEvent.KEYCODE_DPAD_RIGHT
        guard.arm(android.view.KeyEvent(100L, 100L, android.view.KeyEvent.ACTION_DOWN, key, 0))
        assertTrue(guard.consume(android.view.KeyEvent(100L, 200L, android.view.KeyEvent.ACTION_DOWN, key, 1)))
        assertTrue(guard.consume(android.view.KeyEvent(100L, 250L, android.view.KeyEvent.ACTION_UP, key, 0)))
        assertTrue(!guard.consume(android.view.KeyEvent(300L, 300L, android.view.KeyEvent.ACTION_DOWN, key, 0)))
    }

    @Test fun inactiveNeverStartsTheMaterialBackend() {
        compose.setContent {
            val material = rememberSidebarGpuMaterial(false, 90f)
            SideEffect { assertNull(material) }
            Box(Modifier.size(100.dp))
        }
        compose.waitForIdle()
    }

    @Test @SdkSuppress(maxSdkVersion = 30)
    fun blurSwitchControlsTranslucentFallbackOnOlderAndroid() {
        val initialSettings = LayoutSettingsUiState(modernSidebarEnabled = true)
        val effectEnabled = mutableStateOf(initialSettings.modernSidebarBlurEnabled)
        compose.setContent {
            NuvioTheme {
                val material = rememberSidebarGpuMaterial(effectEnabled.value, 90f)
                SideEffect { assertNull(material) }
                Column {
                    LayoutSidebarSection(initialSettings.copy(modernSidebarBlurEnabled = effectEnabled.value)) { event ->
                        if (event is LayoutSettingsEvent.SetModernSidebarBlurEnabled) {
                            effectEnabled.value = event.enabled
                        }
                    }
                    Box(Modifier.size(100.dp).background(Color.White).testTag("fallbackSurface")) {
                        Box(
                            Modifier.fillMaxSize().sidebarGlassSurface(
                                shape = RoundedCornerShape(12.dp),
                                referenceScale = .5f,
                                gpuMaterial = material,
                                translucentFallback = effectEnabled.value,
                                shadowOpacity = 0f
                            )
                        )
                    }
                }
            }
        }
        fun assertSurfaceColor(expected: Color) {
            val pixels = compose.onNodeWithTag("fallbackSurface").captureToImage().toPixelMap()
            val center = pixels[pixels.width / 2, pixels.height / 2]
            assertEquals(expected.red, center.red, .015f)
            assertEquals(expected.green, center.green, .015f)
            assertEquals(expected.blue, center.blue, .015f)
        }

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val toggle = compose.onNodeWithText(context.getString(R.string.layout_modern_sidebar_blur))
        val tint = Color(0xFF363638)
        val translucent = tint.copy(alpha = .95f).compositeOver(Color.White)
        toggle.assertIsOn()
        assertSurfaceColor(translucent)

        toggle.performSemanticsAction(SemanticsActions.OnClick)
        toggle.assertIsOff()
        assertSurfaceColor(tint)

        toggle.performSemanticsAction(SemanticsActions.OnClick)
        toggle.assertIsOn()
        assertSurfaceColor(translucent)
    }

    @Test @SdkSuppress(minSdkVersion = 31)
    fun materialFollowsTwoPanelsAndPreservesNeutralGray() {
        compose.setContent {
            val material = rememberSidebarGpuMaterial(true, 18f)
            SideEffect { assertNotNull(material) }
            Box(Modifier.size(280.dp, 200.dp).testTag("root")) {
                Column(Modifier.fillMaxSize().sidebarGpuSource(material, true)) {
                    Box(Modifier.fillMaxWidth().weight(1f).background(Color.Red))
                    Box(Modifier.fillMaxWidth().weight(1f).background(Color.Blue))
                }
                Box(Modifier.offset(16.dp, 12.dp).size(56.dp)
                    .background(Color.Green).sidebarGpuBackdrop(material).testTag("top"))
                Box(Modifier.offset(16.dp, 132.dp).size(56.dp)
                    .background(Color.Green).sidebarGpuBackdrop(material).testTag("bottom"))
            }
        }
        compose.waitForIdle()
        // Check that the underlying source is actually drawn in the expected
        // orientation, separately from the backdrop's coordinate transform.
        val source = compose.onNodeWithTag("root").captureToImage().toPixelMap()
        val sourceTop = source[source.width * 3 / 4, source.height / 4]
        val sourceBottom = source[source.width * 3 / 4, source.height * 3 / 4]
        assertTrue("Uncovered source must be red above: $sourceTop", sourceTop.red > 0.9f && sourceTop.blue < 0.1f)
        assertTrue("Uncovered source must be blue below: $sourceBottom", sourceBottom.blue > 0.9f && sourceBottom.red < 0.1f)
        val top = compose.onNodeWithTag("top").captureToImage().toPixelMap()
        val bottom = compose.onNodeWithTag("bottom").captureToImage().toPixelMap()
        val a = top[top.width/2,top.height/2]
        val b = bottom[bottom.width/2,bottom.height/2]
        assertTrue("Top must sample red rather than fallback green: $a",a.red > 0.4f && a.red > a.blue && a.green < 0.2f)
        assertTrue("Bottom must sample blue rather than fallback green: $b",b.blue > 0.4f && b.blue > b.red && b.green < 0.2f)
    }

    @Test @SdkSuppress(minSdkVersion = 31)
    fun movingPanelSamplesBothAxesWithoutStaleBackdrop() {
        val moveRight = mutableStateOf(false)
        val moveDown = mutableStateOf(false)
        var engine: SidebarGpuMaterial? = null
        compose.setContent {
            val material = rememberSidebarGpuMaterial(true, 12f)
            SideEffect { engine = material; assertNotNull(material) }
            Box(Modifier.size(240.dp, 240.dp)) {
                Column(Modifier.fillMaxSize().sidebarGpuSource(material, true)) {
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        Box(Modifier.weight(1f).fillMaxSize().background(Color.Red))
                        Box(Modifier.weight(1f).fillMaxSize().background(Color.Green))
                    }
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        Box(Modifier.weight(1f).fillMaxSize().background(Color.Blue))
                        Box(Modifier.weight(1f).fillMaxSize().background(Color.White))
                    }
                }
                Box(Modifier.offset(
                    if (moveRight.value) 156.dp else 24.dp,
                    if (moveDown.value) 156.dp else 24.dp
                ).size(40.dp).background(Color.Magenta)
                    .sidebarGpuBackdrop(material).testTag("moving"))
            }
        }
        fun sample(): Color {
            compose.waitForIdle()
            val pixels = compose.onNodeWithTag("moving").captureToImage().toPixelMap()
            return pixels[pixels.width / 2, pixels.height / 2]
        }
        val red = sample()
        if (Build.VERSION.SDK_INT >= 33) {
            compose.runOnIdle { assertTrue("API 33 must exercise the separate blur axes, not silently pass with the platform fallback", engine?.usesSeparateReferenceAxes == true) }
        }
        assertTrue("Top left must be red: $red", red.red > 0.4f && red.red > red.green && red.red > red.blue)
        compose.runOnIdle { moveRight.value = true }
        val green = sample()
        assertTrue("Top right must be green: $green", green.green > 0.4f && green.green > green.red && green.green > green.blue)
        compose.runOnIdle { moveDown.value = true }
        val white = sample()
        assertEquals(0.502f + 15f / 255f, white.red, 0.04f)
        assertEquals(white.red, white.green, 0.04f)
        assertEquals(white.red, white.blue, 0.04f)
        compose.runOnIdle { moveRight.value = false }
        val blue = sample()
        assertTrue("Bottom left must be blue: $blue", blue.blue > 0.4f && blue.blue > blue.red && blue.blue > blue.green)
    }

    @Test fun capsuleAndExpandedMenuUseSameMaterialThroughoutMorph() {
        val progress = mutableStateOf(0f)
        val sourceColor = mutableStateOf(Color.Red)
        var engine: SidebarGpuMaterial? = null
        compose.setContent {
            // Keep the live source enabled in both visible states.
            val material = rememberSidebarGpuMaterial(true, 12f)
            SideEffect { engine = material }
            Box(Modifier.size(240.dp, 220.dp)) {
                Box(Modifier.fillMaxSize().sidebarGpuSource(material, true)
                    .background(sourceColor.value))
                val p = progress.value
                SidebarMorphSurface(
                    modifier = Modifier.offset(20.dp, 20.dp)
                        .size((100f + 100f * p).dp, (60f + 100f * p).dp)
                        .testTag("morphMaterial"),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape((30f + 22f * p).dp),
                    referenceScale = 1f,
                    opacity = 1f,
                    scale = 1f,
                    material = material
                )
            }
        }
        fun sample(): Color {
            compose.waitForIdle()
            val pixels = compose.onNodeWithTag("morphMaterial").captureToImage().toPixelMap()
            return pixels[pixels.width / 2, pixels.height / 2]
        }
        val capsule = sample()
        val originalEngine = compose.runOnIdle { engine }
        val records = compose.runOnIdle { engine?.pyramidRecordCount }
        if (Build.VERSION.SDK_INT >= 31) {
            assertNotNull(originalEngine)
            assertTrue("Capsule must use red backdrop, not fixed gray: $capsule",
                capsule.red > 0.4f && capsule.red > capsule.blue && capsule.green < 0.2f)
        } else {
            assertNull(originalEngine)
        }
        for (p in listOf(.25f, .5f, 1f, .5f, .25f, 0f)) {
            compose.runOnIdle { progress.value = p }
            val actual = sample()
            assertEquals("Red at progress $p", capsule.red, actual.red, .04f)
            assertEquals("Green at progress $p", capsule.green, actual.green, .04f)
            assertEquals("Blue at progress $p", capsule.blue, actual.blue, .04f)
            compose.runOnIdle {
                assertTrue(engine === originalEngine)
                assertEquals(records, engine?.pyramidRecordCount)
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            compose.runOnIdle { sourceColor.value = Color.Blue }
            val blue = sample()
            assertTrue("Closed capsule must follow live source: $blue",
                blue.blue > .4f && blue.blue > blue.red && blue.green < .2f)
        }
    }

    @Test @SdkSuppress(minSdkVersion = 31)
    fun reusedGpuNodesFollowLiveSourceAndDoNotRenderWhileIdle() {
        val active = mutableStateOf(false)
        val color = mutableStateOf(Color.Red)
        var material: SidebarGpuMaterial? = null
        compose.setContent {
            val engine = rememberSidebarGpuMaterial(active.value, 12f)
            SideEffect { material = engine }
            Box(Modifier.size(200.dp)) {
                Box(Modifier.fillMaxSize().sidebarGpuSource(engine, active.value).background(color.value))
                if (active.value) {
                    Box(Modifier.offset(50.dp,50.dp).size(80.dp).background(Color.Green)
                        .sidebarGpuBackdrop(engine).testTag("liveBackdrop"))
                }
            }
        }
        fun sample(): Color {
            compose.waitForIdle()
            val pixels = compose.onNodeWithTag("liveBackdrop").captureToImage().toPixelMap()
            return pixels[pixels.width/2,pixels.height/2]
        }
        compose.runOnIdle { assertNull(material); active.value = true }
        val red = sample()
        assertTrue("Initial live source is red: $red", red.red > 0.4f && red.red > red.blue)
        val original = compose.runOnIdle { material!! }
        val recorded = compose.runOnIdle { original.pyramidRecordCount }
        assertEquals(1, recorded)
        compose.runOnIdle { color.value = Color.Blue }
        val blue = sample()
        assertTrue("Cached pyramid must reflect changed source: $blue", blue.blue > 0.4f && blue.blue > blue.red)
        compose.runOnIdle { assertEquals(recorded, original.pyramidRecordCount); active.value = false }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(material === original)
            color.value = Color.White
            active.value = true
        }
        val white = sample()
        assertEquals(0.502f + 15f / 255f, white.red, 0.04f)
        assertEquals(white.red, white.green, 0.04f)
        assertEquals(white.red, white.blue, 0.04f)
        compose.runOnIdle {
            assertTrue(material === original)
            assertEquals(recorded, original.pyramidRecordCount)
        }
    }

    @Test @SdkSuppress(minSdkVersion = 31)
    fun constantGrayHasExpectedMaterialColor() {
        compose.setContent {
            val material = rememberSidebarGpuMaterial(true, 20f)
            Box(Modifier.size(180.dp, 180.dp)) {
                Box(Modifier.fillMaxSize().sidebarGpuSource(material, true)
                    .background(Color(0xFF808080)))
                Box(Modifier.offset(40.dp,40.dp).size(80.dp).background(Color.Green)
                    .sidebarGpuBackdrop(material).testTag("gray"))
            }
        }
        compose.waitForIdle()
        val pixels = compose.onNodeWithTag("gray").captureToImage().toPixelMap()
        val c = pixels[pixels.width/2,pixels.height/2]
        val expected = (128f*0.502f+15f)/255f
        assertEquals(expected,c.red,0.025f)
        assertEquals(expected,c.green,0.025f)
        assertEquals(expected,c.blue,0.025f)
    }
}
