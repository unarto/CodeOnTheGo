package com.itsaky.androidide.quickbuild

import androidx.annotation.StringRes
import com.itsaky.androidide.resources.R
import org.appdevforall.cotg.quickbuild.domain.session.QuickBuildStatus

/**
 * What the editor's one-line bottom status bar should do for a Quick Build status change.
 *
 * The bar is the same surface a standard Gradle build narrates task-by-task, so Quick Build
 * uses it the same way: compiling, landed, BUILD FAILED. Resource ids rather than strings so
 * the mapping stays a pure JVM function (testable without a Context) while the surface stays
 * translatable - unlike [quickBuildOutputLines], whose Build Output copy is deliberately
 * untranslated log text.
 */
sealed interface QuickBuildStatusBarUpdate {
	/**
	 * Replace the bar's text.
	 *
	 * @property text the string resource to show.
	 * @property args positional format arguments for [text], in order.
	 * @property onlyIfOwned when true, apply only if Quick Build's text is still on the bar.
	 *   Passive refreshes (like "ready" after a transient state resolves) must not clobber a
	 *   line another writer took over - a standard build's task or result line stays until the
	 *   next build starts.
	 */
	data class Show(
		@StringRes val text: Int,
		val args: List<Any> = emptyList(),
		val onlyIfOwned: Boolean = false,
	) : QuickBuildStatusBarUpdate

	/** Clear the bar - but only if the last write was Quick Build's (the caller tracks that). */
	data object Clear : QuickBuildStatusBarUpdate
}

/**
 * Maps a status change to a status-bar update, or null to leave the bar untouched.
 *
 * Unlike [quickBuildOutputLines] this does not suppress the first emission wholesale: the bar
 * shows state, not history, so an in-progress or failed session must still read correctly after
 * an activity recreation. Only the resting states ([QuickBuildStatus.Hidden],
 * [QuickBuildStatus.UpToDate] with nothing landed) stay silent on first emission, so a
 * "Project initialized" message is not stomped by a session that has nothing to say.
 *
 * @param previous the status before this change; null on the first emission after subscribing.
 * @param current the status now.
 * @return the update to apply, or null for no change.
 */
fun quickBuildStatusBarUpdate(
	previous: QuickBuildStatus?,
	current: QuickBuildStatus,
): QuickBuildStatusBarUpdate? {
	if (previous == current) {
		return null
	}
	return when (current) {
		QuickBuildStatus.Hidden -> {
			QuickBuildStatusBarUpdate.Clear
		}

		QuickBuildStatus.Provisioning -> {
			QuickBuildStatusBarUpdate.Show(R.string.quick_build_provisioning)
		}

		is QuickBuildStatus.Building -> {
			QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_compiling)
		}

		is QuickBuildStatus.UpToDate -> {
			upToDateUpdate(previous, current)
		}

		is QuickBuildStatus.Failed -> {
			// A repeat of the same failure is the derived status settling, not a new failure.
			if (previous is QuickBuildStatus.Failed && previous.failure == current.failure) {
				null
			} else {
				QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_failed)
			}
		}

		is QuickBuildStatus.NeedsFullBuild -> {
			QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_needs_full_build)
		}

		is QuickBuildStatus.Reconnecting -> {
			QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_reconnecting)
		}
	}
}

/**
 * The update for reaching [QuickBuildStatus.UpToDate], which is both "a build just landed" and
 * the session's resting state.
 *
 * @param previous the status before this change.
 * @param current the up-to-date status now.
 * @return the update, or null when arriving here is not news (settling, or first emission).
 */
private fun upToDateUpdate(
	previous: QuickBuildStatus?,
	current: QuickBuildStatus.UpToDate,
): QuickBuildStatusBarUpdate? =
	when {
		// A duration means a build landed - the moment BUILD FAILED must be overwritten.
		current.buildDurationMillis != null -> {
			val text =
				if (current.restarted) {
					R.string.quick_build_status_restarted
				} else {
					R.string.quick_build_status_reloaded
				}
			// Generations are internal bookkeeping - the bar shows only the duration.
			// !! is safe: this branch is guarded by buildDurationMillis != null above.
			QuickBuildStatusBarUpdate.Show(
				text,
				listOf(current.buildDurationMillis!!),
			)
		}

		// First emission of the resting state: nothing landed, say nothing.
		previous == null -> {
			null
		}

		// Settling after a landed build: keep the reloaded line visible.
		previous is QuickBuildStatus.UpToDate -> {
			null
		}

		// Out of any transient state (a cancelled build, a respawned daemon, a cleared
		// failure) with nothing deployed: Quick Build's own transient text must not linger,
		// but this is a passive refresh, not a build landing - if a standard build's task or
		// result line has taken the bar meanwhile (the external-build baseline refresh lands
		// exactly here), that line stays until the next build starts.
		else -> {
			QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_ready, onlyIfOwned = true)
		}
	}
