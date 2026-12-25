package io.github.nativra.ui.dropdown

/** Coordinates owner requests with asynchronous UIKit presentation and dismissal completions. */
internal class DropDownPresentationState {
    internal class Presentation

    var requested: Boolean = false
        private set
    var disposed: Boolean = false
        private set
    var isPresented: Boolean = false
        private set

    private var request: Presentation? = null
    private var active: Presentation? = null
    private var ending: Presentation? = null
    private var actionChosen = false

    val shouldDismissNative: Boolean
        get() = active != null && request !== active && ending == null && !actionChosen

    fun setExpanded(expanded: Boolean) {
        if (disposed) return
        if (expanded && !requested) request = Presentation()
        if (!expanded) request = null
        requested = expanded
    }

    /** Model replacement retires the old native actions without closing the owner's request. */
    fun replaceMenu() {
        if (!disposed && requested && !actionChosen && ending == null) request = Presentation()
    }

    val canConfigure: Boolean
        get() = !disposed && requested && active != null && active === request

    /** A refused configuration never displayed; retain any newer owner request for retry. */
    fun rejectOpening(): Boolean {
        val rejected = active ?: return false
        if (isPresented || ending != null) return false
        active = null
        if (request === rejected) request = Presentation()
        return true
    }

    /** Accept at most one action from the native presentation owning this request. */
    fun consumeAction(presentation: Presentation): Boolean {
        if (disposed || !requested || active !== presentation || request !== presentation || actionChosen) {
            return false
        }
        actionChosen = true
        return true
    }

    /** Called only after the native anchor is attached, sized, and has menu items. */
    fun beginPresentation(): Presentation? {
        if (disposed || !requested || active != null) return null
        return checkNotNull(request).also {
            active = it
            actionChosen = false
        }
    }

    fun didDisplay() {
        if (active != null) isPresented = true
    }

    fun willEnd(): Presentation? {
        if (ending != null) return null
        return active?.also { ending = it }
    }

    /** True only for the still-current owner request's first native dismissal completion. */
    fun didEnd(presentation: Presentation): Boolean {
        if (ending !== presentation) return false
        active = null
        ending = null
        isPresented = false
        val notify = !disposed && requested && request === presentation
        if (request === presentation) {
            request = null
            requested = false
        }
        return notify
    }

    fun dispose() {
        disposed = true
        requested = false
        request = null
        active = null
        ending = null
        isPresented = false
    }
}
