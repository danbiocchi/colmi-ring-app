package dev.ringlab.app.nav

/** What a screen may do to the back stack. Implemented by the shell. */
interface Nav {
    /** Opens [dest]: a tab root switches the tab, anything else is pushed on top. */
    fun go(dest: Dest)

    /** Leaves the current screen (the same as the system back gesture). */
    fun back()
}

/** For previews and tests: a [Nav] that does nothing. */
object NoNav : Nav {
    override fun go(dest: Dest) {}
    override fun back() {}
}
