package com.itsaky.androidide.quickbuild

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.resources.R
import org.appdevforall.cotg.quickbuild.domain.classify.InvalidationReason
import org.appdevforall.cotg.quickbuild.domain.reload.BuildDiagnostic
import org.appdevforall.cotg.quickbuild.domain.session.QuickBuildStatus
import org.appdevforall.cotg.quickbuild.domain.session.SessionFailure
import org.junit.Test

/**
 * What the bottom status bar shows across a Quick Build session.
 *
 * The two behaviours the manual QA pass demanded (2026-08-10) are pinned hardest: a failure
 * must say BUILD FAILED on the bar, and a later successful build must overwrite it - the bar
 * being stuck on BUILD FAILED after a green build was the reported bug.
 */
class QuickBuildStatusBarTest {
	private fun update(
		previous: QuickBuildStatus?,
		current: QuickBuildStatus,
	) = quickBuildStatusBarUpdate(previous, current)

	private fun compileError() =
		QuickBuildStatus.Failed(
			4L,
			SessionFailure.CompileError(
				listOf(BuildDiagnostic(BuildDiagnostic.Severity.ERROR, "boom", "/p/Foo.kt", 12, 5)),
			),
		)

	@Test
	fun `a failure says BUILD FAILED`() {
		val shown = update(QuickBuildStatus.Building(4L), compileError())
		assertThat(shown).isEqualTo(QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_failed))
	}

	@Test
	fun `a landed build overwrites a failure`() {
		// The reported bug: fix the error, build green, bar still reads BUILD FAILED.
		val shown =
			update(
				compileError(),
				QuickBuildStatus.UpToDate(generation = 5L, buildDurationMillis = 1970L),
			)
		assertThat(shown)
			.isEqualTo(
				QuickBuildStatusBarUpdate.Show(
					R.string.quick_build_status_reloaded,
					listOf(1970L),
				),
			)
	}

	@Test
	fun `a restart deploy is phrased as a restart`() {
		val shown =
			update(
				QuickBuildStatus.Building(4L),
				QuickBuildStatus.UpToDate(5L, buildDurationMillis = 2500L, restarted = true),
			)
		assertThat(shown)
			.isEqualTo(
				QuickBuildStatusBarUpdate.Show(
					R.string.quick_build_status_restarted,
					listOf(2500L),
				),
			)
	}

	@Test
	fun `compiling shows while a build runs`() {
		val shown = update(QuickBuildStatus.UpToDate(4L, null), QuickBuildStatus.Building(4L))
		assertThat(shown)
			.isEqualTo(QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_compiling))
	}

	@Test
	fun `an unchanged status leaves the bar alone`() {
		val status = QuickBuildStatus.Building(3L)
		assertThat(update(status, status)).isNull()
	}

	@Test
	fun `the same failure settling does not rewrite the bar`() {
		assertThat(update(compileError(), compileError())).isNull()
	}

	@Test
	fun `settling to the resting state keeps the reloaded line visible`() {
		val landed = QuickBuildStatus.UpToDate(5L, buildDurationMillis = 1970L)
		val settled = QuickBuildStatus.UpToDate(5L, buildDurationMillis = null)
		assertThat(update(landed, settled)).isNull()
	}

	@Test
	fun `first emission of transient states still renders after an activity recreation`() {
		// The bar shows state, not history - a session mid-provision or mid-failure must
		// read correctly when the collector resubscribes.
		assertThat(update(null, QuickBuildStatus.Provisioning))
			.isEqualTo(QuickBuildStatusBarUpdate.Show(R.string.quick_build_provisioning))
		assertThat(update(null, compileError()))
			.isEqualTo(QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_failed))
	}

	@Test
	fun `first emission of resting states says nothing`() {
		assertThat(update(null, QuickBuildStatus.UpToDate(4L, null))).isNull()
	}

	@Test
	fun `a cancelled build does not leave compiling stuck`() {
		val shown = update(QuickBuildStatus.Building(4L), QuickBuildStatus.UpToDate(4L, null))
		assertThat(shown)
			.isEqualTo(
				QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_ready, onlyIfOwned = true),
			)
	}

	@Test
	fun `leaving a failure without a build defers to whoever owns the bar`() {
		// A standard build's baseline refresh moves the session Failed -> UpToDate with no
		// landed Quick Build. That build's own result line is on the bar and must stay until
		// the next build starts, so the "ready" refresh only applies if Quick Build still
		// owns the line.
		val shown = update(compileError(), QuickBuildStatus.UpToDate(4L, null))
		assertThat(shown)
			.isEqualTo(
				QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_ready, onlyIfOwned = true),
			)
	}

	@Test
	fun `a failure line is a takeover so it persists until the next build`() {
		// Bryan's contract (2026-08-10): a failure stays on the bar until the next build
		// takes the line over. The Show must therefore NOT be gated on ownership.
		val shown = update(QuickBuildStatus.Building(4L), compileError()) as QuickBuildStatusBarUpdate.Show
		assertThat(shown.onlyIfOwned).isFalse()
	}

	@Test
	fun `session end clears the bar`() {
		assertThat(update(QuickBuildStatus.UpToDate(4L, null), QuickBuildStatus.Hidden))
			.isEqualTo(QuickBuildStatusBarUpdate.Clear)
	}

	@Test
	fun `an invalidation names the full-build ask`() {
		val shown =
			update(
				QuickBuildStatus.UpToDate(4L, null),
				QuickBuildStatus.NeedsFullBuild(InvalidationReason.MANIFEST_CHANGED, 4L),
			)
		assertThat(shown)
			.isEqualTo(QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_needs_full_build))
	}

	@Test
	fun `a daemon respawn is narrated and ready replaces it`() {
		assertThat(update(QuickBuildStatus.UpToDate(4L, null), QuickBuildStatus.Reconnecting(4L)))
			.isEqualTo(QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_reconnecting))
		assertThat(update(QuickBuildStatus.Reconnecting(4L), QuickBuildStatus.UpToDate(4L, null)))
			.isEqualTo(
				QuickBuildStatusBarUpdate.Show(R.string.quick_build_status_ready, onlyIfOwned = true),
			)
	}
}
