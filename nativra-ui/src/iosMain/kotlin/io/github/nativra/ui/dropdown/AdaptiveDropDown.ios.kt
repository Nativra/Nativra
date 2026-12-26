// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.ui.dropdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.window.PopupProperties
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.utils.applyLayoutDirection
import io.github.nativra.ui.utils.applyTheme
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.toUIImage
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSUUID
import platform.QuartzCore.CALayer
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.*
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference

@OptIn(ExperimentalComposeUiApi::class)
@ExperimentalNativraUiApi
@Composable
actual fun BoxScope.AdaptiveDropDown(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    iosItems: List<AdaptiveDropDownItem>,
    modifier: Modifier,
    offset: DpOffset,
    scrollState: ScrollState,
    properties: PopupProperties,
    shape: Shape,
    containerColor: Color,
    tonalElevation: Dp,
    shadowElevation: Dp,
    border: BorderStroke?,
    iosSections: List<AdaptiveDropDownSection>,
    materialContent: @Composable ColumnScope.() -> Unit,
) {
    if (!supportsProgrammaticNativeMenu(UIDevice.currentDevice.systemVersion)) {
        DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest, modifier = modifier,
            offset = offset, scrollState = scrollState, properties = properties, shape = shape,
            containerColor = containerColor, tonalElevation = tonalElevation,
            shadowElevation = shadowElevation, border = border, content = materialContent)
        return
    }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val darkTheme = isDark(MaterialTheme.colorScheme.surface)
    var postDismissRedrawNonce by remember { mutableIntStateOf(0) }
    val button = remember { DropDownMenuButton() }
    val delegate = remember(button) { DropDownMenuDelegate() }
    SideEffect {
        button.menuDelegate = delegate
        val structureChanged = delegate.updateModel(iosItems, iosSections)
        val presentationStyleChanged = delegate.density != density.density || delegate.layoutDirection != direction
        delegate.density = density.density
        delegate.layoutDirection = direction
        button.onDismissRequest = onDismissRequest
        button.onPresentationEnded = { postDismissRedrawNonce++ }
        button.applyLayoutDirection(direction)
        button.applyTheme(darkTheme)
        if (structureChanged || presentationStyleChanged) button.menuModelChanged()
        button.setExpanded(expanded)
    }
    DisposableEffect(button) { onDispose { button.dispose() } }
    // Keep the transparent pass-through overlay at matchParentSize() continuously so
    // collapsing never triggers a mid-dismissal UIKitView resize transaction that can
    // collide with UIMenu's dismissal portal, and expanding always anchors to the full
    // trigger bounds. DropDownMenuButton.hitTest returns null so it never steals touches.
    // Reading postDismissRedrawNonce inside drawBehind forces a Compose MetalRedrawer
    // frame after UIMenu portal teardown so CAMetalLayer presentation never stalls.
    val anchorModifier = modifier
        .matchParentSize()
        .offset(offset.x, offset.y)
        .drawBehind {
            @Suppress("UNUSED_EXPRESSION")
            postDismissRedrawNonce
        }
    UIKitView(
        factory = { button },
        modifier = anchorModifier,
        properties = UIKitInteropProperties(
            interactionMode = null,
            isNativeAccessibilityEnabled = false,
            placedAsOverlay = true,
        ),
        onRelease = { it.dispose() },
    )
}

/** Public UIKit lifecycle callbacks, rather than fabricated private gesture recognizers. */
@OptIn(ExperimentalNativeApi::class)
internal class DropDownMenuButton : UIButton(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)),
    UIContextMenuInteractionDelegateProtocol {
    var onDismissRequest: () -> Unit = {}
    var onPresentationEnded: () -> Unit = {}
    private val presentation = DropDownPresentationState()
    private var activeIdentifier: NSUUID? = null
    private var lastHostWindowRef: WeakReference<UIWindow>? = null
    private var updateScheduled = false
    var menuDelegate: DropDownMenuDelegate? = null
    internal val isMenuPresented: Boolean get() = presentation.isPresented

    init {
        opaque = false
        backgroundColor = UIColor.clearColor
        showsMenuAsPrimaryAction = true
        isAccessibilityElement = false
    }

    // Never intercept Compose pointer hits on underlying anchor controls while still
    // allowing programmatic UIButton.performPrimaryAction() to present UIMenu.
    override fun hitTest(point: CValue<CGPoint>, withEvent: UIEvent?): UIView? = null

    fun setExpanded(expanded: Boolean) {
        presentation.setExpanded(expanded)
        scheduleUpdatePresentation()
    }

    fun menuModelChanged() {
        presentation.replaceMenu()
    }

    private fun scheduleUpdatePresentation() {
        if (presentation.disposed) return
        if (presentation.shouldDismissNative) {
            contextMenuInteraction?.dismissMenu()
            return
        }
        if (updateScheduled) return
        updateScheduled = true
        // Always defer performPrimaryAction() out of Compose's SideEffect / UIKit's
        // layoutSubviews commit so the current UIKitInteropTransaction finishes cleanly
        // before UIKit opens the context-menu portal window.
        dispatch_async(dispatch_get_main_queue()) {
            updateScheduled = false
            updatePresentation()
        }
    }

    fun updatePresentation() {
        if (presentation.disposed) return
        if (presentation.shouldDismissNative) {
            contextMenuInteraction?.dismissMenu()
            return
        }
        val delegate = menuDelegate ?: return
        val attachedWindow = window ?: return
        lastHostWindowRef = WeakReference(attachedWindow)
        if (!delegate.hasItems) return
        if (!bounds.useContents { size.width > 0 && size.height > 0 }) return
        val opening = presentation.beginPresentation() ?: return
        // Every opening gets new actions bound to this exact native request without retaining UIButton.
        val state = presentation
        menu = delegate.buildMenu { state.consumeAction(opening) }
        performPrimaryAction()
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        window?.let { attached ->
            lastHostWindowRef = WeakReference(attached)
            scheduleUpdatePresentation()
        }
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        if (window != null && bounds.useContents { size.width > 0 && size.height > 0 }) {
            scheduleUpdatePresentation()
        }
    }

    // UIControl's category methods are final extensions in Kotlin/Native, not
    // overridable class members. Adopt the public delegate protocol explicitly
    // and supply our menu configuration instead of inventing a category super call.
    @ObjCSignatureOverride
    override fun contextMenuInteraction(
        interaction: UIContextMenuInteraction,
        configurationForMenuAtLocation: CValue<CGPoint>,
    ): UIContextMenuConfiguration? {
        if (!sameInteraction(interaction)) return null
        if (!presentation.canConfigure) {
            retryRejectedOpening()
            return null
        }
        val requestedMenu = menu ?: run {
            retryRejectedOpening()
            return null
        }
        val identifier = activeIdentifier ?: NSUUID().also { activeIdentifier = it }
        return UIContextMenuConfiguration.configurationWithIdentifier(
            identifier = identifier, previewProvider = null, actionProvider = { requestedMenu },
        )
    }

    private fun retryRejectedOpening() {
        if (presentation.rejectOpening()) {
            activeIdentifier = null
            // A nil configuration has no display/end callback. Retry a newer request only
            // after leaving the delegate stack; disposal is checked by updatePresentation.
            scheduleUpdatePresentation()
        }
    }

    @ObjCSignatureOverride
    override fun contextMenuInteraction(
        interaction: UIContextMenuInteraction,
        willDisplayMenuForConfiguration: UIContextMenuConfiguration,
        animator: UIContextMenuInteractionAnimatingProtocol?,
    ) {
        if (!sameInteraction(interaction) || !ownsConfiguration(willDisplayMenuForConfiguration)) return
        presentation.didDisplay()
        if (presentation.shouldDismissNative || presentation.disposed) interaction.dismissMenu()
    }

    @ObjCSignatureOverride
    override fun contextMenuInteraction(
        interaction: UIContextMenuInteraction,
        willEndForConfiguration: UIContextMenuConfiguration,
        animator: UIContextMenuInteractionAnimatingProtocol?,
    ) {
        if (!sameInteraction(interaction) || !ownsConfiguration(willEndForConfiguration)) return
        val hostWindow = window ?: lastHostWindowRef?.get()
        val ending = presentation.willEnd() ?: return
        val finished = finish@{
            if (!ownsConfiguration(willEndForConfiguration)) return@finish
            activeIdentifier = null
            val shouldNotify = presentation.didEnd(ending)
            if (shouldNotify) onDismissRequest()
            onPresentationEnded()
            kickstartComposeMetalPresentation(hostWindow)
            // Also schedule one runloop turn later so UIKit's _UIContextMenuContainerView
            // portal teardown has fully committed before Compose redraws its CAMetalLayer.
            dispatch_async(dispatch_get_main_queue()) {
                if (!presentation.disposed) onPresentationEnded()
                kickstartComposeMetalPresentation(hostWindow)
            }
            scheduleUpdatePresentation()
        }
        if (animator != null) animator.addCompletion(finished) else finished()
    }

    private fun ownsConfiguration(configuration: UIContextMenuConfiguration): Boolean =
        activeIdentifier?.let { it == configuration.identifier } == true

    private fun sameInteraction(interaction: UIContextMenuInteraction): Boolean =
        interaction.objcPtr() == contextMenuInteraction?.objcPtr()

    fun dispose() {
        if (presentation.disposed) return
        val hostWindow = window ?: lastHostWindowRef?.get()
        val wasActive = presentation.isPresented
        menuDelegate?.dispose()
        menuDelegate = null
        presentation.dispose()
        activeIdentifier = null
        onDismissRequest = {}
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

/**
 * Forces UIKit and Compose's host CAMetalLayer to schedule a fresh presentation pass
 * after UIMenu's context-menu portal window finishes dismissing, preventing stale frames
 * even when the dropdown was disposed during navigation or expanded=false updates.
 */
internal fun kickstartComposeMetalPresentation(hostWindow: UIWindow?) {
    val rootView = hostWindow?.rootViewController?.viewIfLoaded ?: return
    rootView.setNeedsLayout()
    rootView.setNeedsDisplay()
    invalidateMetalLayers(rootView.layer)
}

private fun invalidateMetalLayers(layer: CALayer?) {
    val current = layer ?: return
    if (current is CAMetalLayer) {
        current.setNeedsDisplay()
    }
    current.sublayers?.forEach { sublayer ->
        if (sublayer is CALayer) invalidateMetalLayers(sublayer)
    }
}

internal class DropDownMenuDelegate {
    private var disposed = false
    private var items: List<AdaptiveDropDownItem> = emptyList()
    private var sections: List<AdaptiveDropDownSection> = emptyList()
    private var structureSignature: List<Any?> = emptyList()
    var density = 1f
    var layoutDirection = LayoutDirection.Ltr
    val hasItems: Boolean
        get() = items.isNotEmpty() || sections.any { it.items.isNotEmpty() }

    /**
     * Refreshes the latest item/section callbacks in place and returns `true` only when
     * the visible menu structure (titles, icons, flags, section layout) changed. This
     * prevents ordinary parent recompositions from dismissing and reopening an open UIMenu
     * while guaranteeing taps always invoke the latest Compose `onClick` closure.
     */
    fun updateModel(items: List<AdaptiveDropDownItem>, sections: List<AdaptiveDropDownSection>): Boolean {
        if (disposed) return false
        val snapshotItems = items.toList()
        val snapshotSections = sections.map { it.copy(items = it.items.toList()) }
        val nextSignature = buildStructureSignature(snapshotItems, snapshotSections)
        this.items = snapshotItems
        this.sections = snapshotSections
        if (nextSignature == structureSignature) return false
        structureSignature = nextSignature
        return true
    }

    fun dispose() {
        disposed = true
        items = emptyList()
        sections = emptyList()
        structureSignature = emptyList()
    }

    fun buildMenu(canInvoke: () -> Boolean): UIMenu = UIMenu.menuWithTitle("", children =
        items.mapIndexed { index, item ->
            action(item, callback(index, null, canInvoke))
        } + sections.mapIndexedNotNull { sectionIndex, section ->
            if (section.items.isEmpty()) return@mapIndexedNotNull null
            UIMenu.menuWithTitle(section.title, image = null, identifier = null,
                options = UIMenuOptionsDisplayInline,
                children = section.items.mapIndexed { index, item ->
                    action(item, callback(index, sectionIndex, canInvoke))
                })
        })

    private fun callback(
        itemIndex: Int,
        sectionIndex: Int?,
        canInvoke: () -> Boolean,
    ): () -> Unit = action@{
        if (disposed) return@action
        val item = if (sectionIndex == null) items.getOrNull(itemIndex)
            else sections.getOrNull(sectionIndex)?.items?.getOrNull(itemIndex)
        if (item != null && !item.isDisabled && canInvoke()) item.onClick()
    }

    private fun action(item: AdaptiveDropDownItem, onClick: () -> Unit): UIAction =
        UIAction.actionWithTitle(item.title, image = item.iosIcon?.toUIImage(density, layoutDirection), identifier = null) {
            onClick()
        }.apply {
            var flags = 0uL
            if (item.isDestructive) flags = flags or UIMenuElementAttributesDestructive
            if (item.isDisabled) flags = flags or UIMenuElementAttributesDisabled
            attributes = flags
        }

    private fun buildStructureSignature(
        items: List<AdaptiveDropDownItem>,
        sections: List<AdaptiveDropDownSection>,
    ): List<Any?> = listOf(
        items.map { itemSignature(it) },
        sections.map { section -> listOf(section.title, section.items.map { itemSignature(it) }) },
    )

    private fun itemSignature(item: AdaptiveDropDownItem): List<Any?> =
        listOf(item.title, item.iosIcon, item.isDestructive, item.isDisabled)
}
