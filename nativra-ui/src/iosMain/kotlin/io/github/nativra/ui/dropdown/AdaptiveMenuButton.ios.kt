@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.ui.dropdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.window.PopupProperties
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.utils.applyLayoutDirection
import io.github.nativra.ui.utils.applyTheme
import io.github.nativra.ui.utils.isDark
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSUUID
import platform.UIKit.UIAccessibilityTraitButton
import platform.UIKit.UIButton
import platform.UIKit.UIColor
import platform.UIKit.UIContextMenuConfiguration
import platform.UIKit.UIContextMenuInteraction
import platform.UIKit.UIContextMenuInteractionAnimatingProtocol
import platform.UIKit.UIContextMenuInteractionDelegateProtocol
import platform.UIKit.UIDevice
import platform.UIKit.UIWindow
import platform.UIKit.accessibilityLabel
import platform.UIKit.accessibilityTraits
import platform.UIKit.isAccessibilityElement
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference

@OptIn(ExperimentalComposeUiApi::class)
@ExperimentalNativraUiApi
@Composable
actual fun AdaptiveMenuButton(
    items: List<AdaptiveDropDownItem>,
    modifier: Modifier,
    sections: List<AdaptiveDropDownSection>,
    enabled: Boolean,
    contentDescription: String?,
    offset: DpOffset,
    properties: PopupProperties,
    shape: Shape,
    containerColor: Color,
    tonalElevation: Dp,
    shadowElevation: Dp,
    border: BorderStroke?,
    materialContent: (@Composable ColumnScope.(dismiss: () -> Unit) -> Unit)?,
    trigger: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val darkTheme = isDark(MaterialTheme.colorScheme.surface)
    var postDismissRedrawNonce by remember { mutableIntStateOf(0) }
    val button = remember { NativeMenuTriggerButton() }
    val delegate = remember(button) { DropDownMenuDelegate() }
    val supportsProgrammatic = remember { supportsProgrammaticNativeMenu(UIDevice.currentDevice.systemVersion) }
    val hasItems = items.isNotEmpty() || sections.any { it.items.isNotEmpty() }
    val interactive = enabled && hasItems
    val useNativeAccessibility = contentDescription != null || !supportsProgrammatic

    SideEffect {
        button.menuDelegate = delegate
        val structureChanged = delegate.updateModel(items, sections)
        val presentationStyleChanged =
            delegate.density != density.density || delegate.layoutDirection != direction
        delegate.density = density.density
        delegate.layoutDirection = direction
        button.onPresentationEnded = { postDismissRedrawNonce++ }
        button.menuOffsetX = if (direction == LayoutDirection.Rtl) -offset.x.value.toDouble() else offset.x.value.toDouble()
        button.menuOffsetY = offset.y.value.toDouble()
        button.applyLayoutDirection(direction)
        button.applyTheme(darkTheme)
        val canPresent = enabled && delegate.hasItems
        button.enabled = canPresent
        button.userInteractionEnabled = canPresent
        button.accessibilityLabel = contentDescription ?: if (!supportsProgrammatic) "Menu" else null
        if (!canPresent || (structureChanged && button.isPresentingMenu)) {
            button.contextMenuInteraction?.dismissMenu()
        }
        if (structureChanged || presentationStyleChanged || button.menu == null) {
            button.refreshMenu()
        }
    }

    DisposableEffect(button) { onDispose { button.dispose() } }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .drawBehind {
                @Suppress("UNUSED_EXPRESSION")
                postDismissRedrawNonce
            },
        contentAlignment = Alignment.Center,
    ) {
        val triggerSemanticsModifier = if (useNativeAccessibility) {
            Modifier.clearAndSetSemantics {}
        } else {
            Modifier.semantics(mergeDescendants = true) {
                role = Role.Button
                if (!interactive) {
                    disabled()
                } else {
                    onClick {
                        button.performPrimaryAction()
                        true
                    }
                }
            }
        }
        Box(
            modifier = triggerSemanticsModifier,
            contentAlignment = Alignment.Center,
            content = trigger,
        )
        UIKitView(
            factory = { button },
            modifier = Modifier.matchParentSize(),
            properties = UIKitInteropProperties(
                interactionMode = UIKitInteropInteractionMode.NonCooperative,
                isNativeAccessibilityEnabled = useNativeAccessibility,
                placedAsOverlay = true,
            ),
            onRelease = { it.dispose() },
        )
    }
}

/**
 * Genuine native UIKit [UIButton] configured with `showsMenuAsPrimaryAction = true` so a single
 * tap presents the attached `UIMenu` directly, while explicitly adopting
 * [UIContextMenuInteractionDelegateProtocol] to kickstart Compose's `CAMetalLayer` presentation
 * after menu dismissal (preventing iOS 26 post-dismissal stalls).
 */
@OptIn(ExperimentalNativeApi::class)
internal class NativeMenuTriggerButton : UIButton(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)),
    UIContextMenuInteractionDelegateProtocol {
    var menuDelegate: DropDownMenuDelegate? = null
    var onPresentationEnded: () -> Unit = {}
    var menuOffsetX: Double = 0.0
    var menuOffsetY: Double = 0.0
    private var disposed = false
    private var menuGeneration = 0L
    private var activeIdentifier: NSUUID? = null
    private var lastHostWindowRef: WeakReference<UIWindow>? = null
    val isPresentingMenu: Boolean get() = activeIdentifier != null

    init {
        opaque = false
        backgroundColor = UIColor.clearColor
        showsMenuAsPrimaryAction = true
        isAccessibilityElement = true
        accessibilityTraits = UIAccessibilityTraitButton
    }

    fun refreshMenu() {
        if (disposed) return
        val generation = ++menuGeneration
        val delegate = menuDelegate
        val weakSelf = WeakReference(this)
        menu = if (delegate != null && delegate.hasItems) {
            delegate.buildMenu {
                val current = weakSelf.get()
                current != null && !current.disposed && current.enabled && current.menuGeneration == generation
            }
        } else {
            null
        }
    }

    override fun menuAttachmentPointForConfiguration(
        configuration: UIContextMenuConfiguration,
    ): CValue<CGPoint> {
        val base = super.menuAttachmentPointForConfiguration(configuration)
        if (menuOffsetX == 0.0 && menuOffsetY == 0.0) return base
        return base.useContents { CGPointMake(x + menuOffsetX, y + menuOffsetY) }
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        window?.let { lastHostWindowRef = WeakReference(it) }
    }

    @ObjCSignatureOverride
    override fun contextMenuInteraction(
        interaction: UIContextMenuInteraction,
        configurationForMenuAtLocation: CValue<CGPoint>,
    ): UIContextMenuConfiguration? {
        if (disposed || !enabled || !sameInteraction(interaction)) return null
        val requestedMenu = menu ?: return null
        window?.let { lastHostWindowRef = WeakReference(it) }
        val identifier = NSUUID().also { activeIdentifier = it }
        return UIContextMenuConfiguration.configurationWithIdentifier(
            identifier = identifier,
            previewProvider = null,
            actionProvider = { requestedMenu },
        )
    }

    @ObjCSignatureOverride
    override fun contextMenuInteraction(
        interaction: UIContextMenuInteraction,
        willEndForConfiguration: UIContextMenuConfiguration,
        animator: UIContextMenuInteractionAnimatingProtocol?,
    ) {
        if (!sameInteraction(interaction)) return
        val hostWindow = window ?: lastHostWindowRef?.get()
        val finished = {
            if (activeIdentifier == willEndForConfiguration.identifier) {
                activeIdentifier = null
            }
            if (!disposed) onPresentationEnded()
            kickstartComposeMetalPresentation(hostWindow)
            dispatch_async(dispatch_get_main_queue()) {
                if (!disposed) onPresentationEnded()
                kickstartComposeMetalPresentation(hostWindow)
            }
        }
        if (animator != null) animator.addCompletion(finished) else finished()
    }

    private fun sameInteraction(interaction: UIContextMenuInteraction): Boolean =
        interaction.objcPtr() == contextMenuInteraction?.objcPtr()

    fun dispose() {
        if (disposed) return
        disposed = true
        val hostWindow = window ?: lastHostWindowRef?.get()
        val wasActive = activeIdentifier != null
        activeIdentifier = null
        menuDelegate?.dispose()
        menuDelegate = null
        onPresentationEnded = {}
        contextMenuInteraction?.dismissMenu()
        menu = null
        lastHostWindowRef = null
        if (wasActive) {
            dispatch_async(dispatch_get_main_queue()) {
                kickstartComposeMetalPresentation(hostWindow)
            }
        }
    }
}
