package com.itsaky.androidide.quickbuild

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.appdevforall.cotg.quickbuild.domain.session.QuickBuildStatus
import org.appdevforall.cotg.quickbuild.domain.telemetry.E2eTimeline

/**
 * Carries a Quick Build session's narration to the Build Output pane, whatever the editor
 * activity is doing at the time (ADFA-4128).
 *
 * The narration used to be collected inside the activity's `repeatOnLifecycle(STARTED)`, which
 * loses builds twice over: a build the user backgrounded CoGo to watch narrates into a cancelled
 * collector, and the status [kotlinx.coroutines.flow.StateFlow]'s replay on return arrives as a
 * first emission, which [quickBuildOutputLines] rightly says nothing about. Whole generations
 * went missing from the pane - Bryan's manual QA saw timings for the newest one only.
 *
 * So the collector lives as long as the session instead, and lines produced while no pane is
 * bound queue here until one is.
 *
 * Confined to [scope]: every field is touched only from a coroutine on it, so the session
 * thread's timing lines and the main thread's bind/unbind need no lock.
 *
 * @property scope the session-lifetime scope the narration is collected and delivered on. In the
 *   app it dispatches on Main, since delivery ends in a view.
 */
class QuickBuildOutputNarrator(
	private val scope: CoroutineScope,
) {
	/** Lines with nowhere to go yet; oldest first. Bounded - see [MAX_PENDING]. */
	private val pending = ArrayDeque<String>()

	private var sink: ((String) -> Unit)? = null

	/**
	 * Starts narrating a session's status changes; call once per session manager.
	 *
	 * @param status the session's status stream, collected until [scope] dies.
	 */
	fun attach(status: Flow<QuickBuildStatus>) {
		scope.launch {
			var previous: QuickBuildStatus? = null
			status.collect { current ->
				quickBuildOutputLines(previous, current).forEach(::write)
				previous = current
			}
		}
	}

	/**
	 * Narrates one completed save-to-live loop's stage timings.
	 *
	 * @param timeline the finished loop; renders nothing when it carries no measured stage.
	 */
	fun narrate(timeline: E2eTimeline) {
		scope.launch {
			quickBuildTimingLine(timeline)?.let(::write)
		}
	}

	/**
	 * Points the narration at a pane, flushing whatever accumulated while there was none.
	 *
	 * @param sink appends one line to the pane; must tolerate being called after the activity
	 *   that owns it starts tearing down, since the flush is asynchronous.
	 */
	fun bind(sink: (String) -> Unit) {
		scope.launch {
			this@QuickBuildOutputNarrator.sink = sink
			while (pending.isNotEmpty()) {
				sink(pending.removeFirst())
			}
		}
	}

	/**
	 * Stops delivering to a pane; later lines queue for the next [bind].
	 *
	 * @param sink the same instance passed to [bind]. A stale unbind (a destroyed activity
	 *   racing a new one's bind) is ignored, which is why identity is checked.
	 */
	fun unbind(sink: (String) -> Unit) {
		scope.launch {
			if (this@QuickBuildOutputNarrator.sink === sink) {
				this@QuickBuildOutputNarrator.sink = null
			}
		}
	}

	private fun write(line: String) {
		val target = sink
		if (target != null) {
			target(line)
			return
		}
		// A pane that never comes back (the user left the editor) must not grow this forever.
		if (pending.size >= MAX_PENDING) {
			pending.removeFirst()
		}
		pending.addLast(line)
	}

	companion object {
		/** Deep enough for many generations of narration; a long absence drops the oldest. */
		private const val MAX_PENDING = 200
	}
}
