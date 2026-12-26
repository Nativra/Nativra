@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.ui.search

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.utils.applyLayoutDirection
import io.github.nativra.ui.utils.applyTheme
import io.github.nativra.ui.utils.toUIColor
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.setValue
import platform.Foundation.valueForKey
import platform.UIKit.NSTextAlignmentNatural
import platform.UIKit.NSTextAlignmentRight
import platform.UIKit.UIColor
import platform.UIKit.UIImage
import platform.UIKit.UISearchBar
import platform.UIKit.UISearchBarDelegateProtocol
import platform.UIKit.UISearchBarStyle
import platform.UIKit.UITraitCollection
import platform.UIKit.UIView
import platform.UIKit.accessibilityLabel
import platform.darwin.NSObject
import kotlin.math.abs

@OptIn(ExperimentalComposeUiApi::class)
@ExperimentalNativraUiApi
@Composable
actual fun AdaptiveSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier,
    placeholder: String,
    onSearch: (String) -> Unit,
    enabled: Boolean,
    showCancelButton: Boolean,
    onCancel: (() -> Unit)?,
    textFieldTestTag: String?,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val layoutDirection = LocalLayoutDirection.current
    val manager = remember { NativeSearchBarManager() }
    var measuredHeightDp by remember { mutableStateOf(56.dp) }

    SideEffect {
        manager.onQueryChange = onQueryChange
        manager.onSearch = onSearch
        manager.onCancel = onCancel
        manager.showCancelButton = showCancelButton
        manager.enabled = enabled
    }

    DisposableEffect(manager) {
        onDispose { manager.dispose() }
    }

    UIKitView(
        factory = {
            manager.host.apply {
                onMeasuredHeight = { heightPt ->
                    val next = heightPt.coerceAtLeast(44.0).dp
                    if (abs(next.value - measuredHeightDp.value) >= 0.5f) {
                        measuredHeightDp = next
                    }
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .height(measuredHeightDp),
        update = {
            manager.update(
                query = query,
                placeholder = placeholder,
                enabled = enabled,
                showCancelButton = showCancelButton,
                isDark = isDark,
                layoutDirection = layoutDirection,
                testTag = textFieldTestTag,
            )
        },
        onRelease = { manager.dispose() },
        properties = UIKitInteropProperties(
            interactionMode = UIKitInteropInteractionMode.NonCooperative,
            isNativeAccessibilityEnabled = true,
            placedAsOverlay = true,
        ),
    )
}

internal class NativeSearchBarHost(
    internal val searchBar: UISearchBar,
) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    private var lastHeight = 0.0
    var onMeasuredHeight: ((Double) -> Unit)? = null
        set(value) {
            field = value
            if (value != null) {
                lastHeight = 0.0
                setNeedsLayout()
            }
        }

    init {
        opaque = false
        backgroundColor = UIColor.clearColor
        clipsToBounds = false
        searchBar.translatesAutoresizingMaskIntoConstraints = true
        addSubview(searchBar)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        searchBar.setFrame(bounds)
        if (superview == null) return
        val proposedSize = bounds.useContents { CGSizeMake(size.width, 0.0) }
        if (proposedSize.useContents { width <= 0.0 }) return
        val fittedHeight = searchBar.sizeThatFits(proposedSize).useContents { height }
        if (fittedHeight > 0.0 && abs(fittedHeight - lastHeight) >= 0.5) {
            lastHeight = fittedHeight
            onMeasuredHeight?.invoke(fittedHeight)
        }
    }

    override fun didMoveToSuperview() {
        super.didMoveToSuperview()
        if (superview != null) {
            lastHeight = 0.0
            setNeedsLayout()
        }
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        if (window != null) setNeedsLayout()
    }

    override fun traitCollectionDidChange(previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        lastHeight = 0.0
        setNeedsLayout()
    }
}

internal class NativeSearchBarManager {
    private var disposed = false
    private var isEditing = false
    private var lastAppliedComposeQuery: String? = null
    private var lastEnabled: Boolean? = null
    private var lastShowCancelButton: Boolean? = null
    private var lastIsDark: Boolean? = null
    private var lastLayoutDirection: LayoutDirection? = null
    private val pendingEmittedQueries = ArrayDeque<String>()
    var onQueryChange: (String) -> Unit = {}
    var onSearch: (String) -> Unit = {}
    var onCancel: (() -> Unit)? = null
    var showCancelButton: Boolean = true
    var enabled: Boolean = true

    internal val searchBar: UISearchBar = UISearchBar(frame = CGRectMake(0.0, 0.0, 0.0, 56.0)).apply {
        searchBarStyle = UISearchBarStyle.UISearchBarStyleMinimal
        opaque = false
        backgroundColor = UIColor.clearColor
        barTintColor = UIColor.clearColor
        translucent = true
        backgroundImage = UIImage()
    }

    internal val host: NativeSearchBarHost = NativeSearchBarHost(searchBar)

    private var delegate: NativeSearchBarDelegate? = null

    private fun recordEmittedQuery(value: String) {
        if (pendingEmittedQueries.size >= 32) {
            pendingEmittedQueries.removeFirst()
        }
        pendingEmittedQueries.addLast(value)
    }

    init {
        val searchDelegate = NativeSearchBarDelegate(
            shouldBeginEditing = { !disposed && enabled },
            onTextDidChange = { textDidChange ->
                if (!disposed && enabled) {
                    recordEmittedQuery(textDidChange)
                    updateCancelVisibility(animated = true)
                    onQueryChange(textDidChange)
                }
            },
            onDidBeginEditing = {
                if (!disposed) {
                    isEditing = true
                    updateCancelVisibility(animated = true)
                }
            },
            onDidEndEditing = {
                if (!disposed) {
                    isEditing = false
                    updateCancelVisibility(animated = true)
                }
            },
            onSearchClicked = { bar ->
                if (!disposed && enabled) {
                    val currentText = bar.text ?: ""
                    bar.resignFirstResponder()
                    onSearch(currentText)
                }
            },
            onCancelClicked = { bar ->
                if (!disposed && enabled) {
                    isEditing = false
                    recordEmittedQuery("")
                    bar.text = ""
                    bar.setShowsCancelButton(false, animated = true)
                    bar.resignFirstResponder()
                    onQueryChange("")
                    onCancel?.invoke()
                }
            },
        )
        delegate = searchDelegate
        searchBar.delegate = searchDelegate
    }

    fun update(
        query: String,
        placeholder: String,
        enabled: Boolean,
        showCancelButton: Boolean,
        isDark: Boolean,
        layoutDirection: LayoutDirection,
        testTag: String?,
    ) {
        if (disposed) return
        this.enabled = enabled
        this.showCancelButton = showCancelButton

        val textField = searchBar.searchTextField
        var externalQueryUpdated = false
        if (query != lastAppliedComposeQuery) {
            val matchedIndex = pendingEmittedQueries.indexOfLast { it == query }
            if (matchedIndex >= 0) {
                repeat(matchedIndex + 1) { pendingEmittedQueries.removeFirst() }
                if (pendingEmittedQueries.isEmpty() && (searchBar.text ?: "") != query && textField.markedTextRange == null) {
                    searchBar.text = query
                    externalQueryUpdated = true
                }
                lastAppliedComposeQuery = query
            } else {
                pendingEmittedQueries.clear()
                if (textField.markedTextRange != null) {
                    textField.unmarkText()
                }
                if ((searchBar.text ?: "") != query) {
                    searchBar.text = query
                    externalQueryUpdated = true
                }
                lastAppliedComposeQuery = query
            }
        } else if ((searchBar.text ?: "") == query && pendingEmittedQueries.lastOrNull() == query) {
            pendingEmittedQueries.clear()
        }
        if (searchBar.placeholder != placeholder) {
            searchBar.placeholder = placeholder
        }
        val effectiveTag = testTag?.takeIf { it.isNotBlank() }
        if ((textField.valueForKey("accessibilityIdentifier") as? String) != effectiveTag) {
            textField.setValue(effectiveTag, forKey = "accessibilityIdentifier")
        }
        val effectiveLabel = placeholder.takeIf { it.isNotEmpty() }
        if (textField.accessibilityLabel != effectiveLabel) {
            textField.accessibilityLabel = effectiveLabel
        }

        val enabledChanged = lastEnabled != enabled
        val showCancelChanged = lastShowCancelButton != showCancelButton
        if (enabledChanged) {
            lastEnabled = enabled
            searchBar.userInteractionEnabled = enabled
            textField.enabled = enabled
            searchBar.alpha = if (enabled) 1.0 else 0.45
            if (!enabled) {
                if (isEditing || textField.isFirstResponder()) {
                    isEditing = false
                    searchBar.resignFirstResponder()
                }
                searchBar.setShowsCancelButton(false, animated = false)
            }
        }
        if (showCancelChanged) {
            lastShowCancelButton = showCancelButton
        }
        if (enabled && (enabledChanged || showCancelChanged || externalQueryUpdated)) {
            updateCancelVisibility(animated = false)
        }

        if (lastIsDark != isDark) {
            lastIsDark = isDark
            val accent = if (isDark) Color(0xFF6AB2FF) else Color(0xFF0055D4)
            searchBar.tintColor = accent.toUIColor()
            searchBar.applyTheme(isDark)
            host.applyTheme(isDark)
        }
        if (lastLayoutDirection != layoutDirection) {
            lastLayoutDirection = layoutDirection
            searchBar.applyLayoutDirection(layoutDirection)
            textField.applyLayoutDirection(layoutDirection)
            textField.textAlignment = if (layoutDirection == LayoutDirection.Rtl) {
                NSTextAlignmentRight
            } else {
                NSTextAlignmentNatural
            }
        }
    }

    private fun updateCancelVisibility(animated: Boolean) {
        // Native UISearchBar disables its Cancel UIButton whenever not first responder; keep
        // Cancel visible strictly during active editing (clear (x) stays tappable otherwise).
        val shouldShow = enabled && showCancelButton && isEditing
        if (searchBar.showsCancelButton != shouldShow) {
            searchBar.setShowsCancelButton(shouldShow, animated = animated)
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        isEditing = false
        pendingEmittedQueries.clear()
        host.onMeasuredHeight = null
        searchBar.resignFirstResponder()
        searchBar.delegate = null
        delegate?.release()
        delegate = null
        onQueryChange = {}
        onSearch = {}
        onCancel = null
    }
}

private class NativeSearchBarDelegate(
    private var shouldBeginEditing: (() -> Boolean)?,
    private var onTextDidChange: ((String) -> Unit)?,
    private var onDidBeginEditing: (() -> Unit)?,
    private var onDidEndEditing: (() -> Unit)?,
    private var onSearchClicked: ((UISearchBar) -> Unit)?,
    private var onCancelClicked: ((UISearchBar) -> Unit)?,
) : NSObject(), UISearchBarDelegateProtocol {
    override fun searchBarShouldBeginEditing(searchBar: UISearchBar): Boolean =
        shouldBeginEditing?.invoke() ?: false

    override fun searchBar(searchBar: UISearchBar, textDidChange: String) {
        onTextDidChange?.invoke(textDidChange)
    }

    override fun searchBarTextDidBeginEditing(searchBar: UISearchBar) {
        onDidBeginEditing?.invoke()
    }

    override fun searchBarTextDidEndEditing(searchBar: UISearchBar) {
        onDidEndEditing?.invoke()
    }

    override fun searchBarSearchButtonClicked(searchBar: UISearchBar) {
        onSearchClicked?.invoke(searchBar)
    }

    override fun searchBarCancelButtonClicked(searchBar: UISearchBar) {
        onCancelClicked?.invoke(searchBar)
    }

    fun release() {
        shouldBeginEditing = null
        onTextDidChange = null
        onDidBeginEditing = null
        onDidEndEditing = null
        onSearchClicked = null
        onCancelClicked = null
    }
}
