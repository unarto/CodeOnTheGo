package com.itsaky.androidide.quickbuild

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.appdevforall.cotg.quickbuild.domain.session.QuickBuildStatus
import org.appdevforall.cotg.quickbuild.domain.telemetry.E2eTimeline
import org.junit.Test

/**
 * The property this class exists for: a build narrates into the Build Output pane whether or not
 * an editor activity is on screen.
 *
 * The bug it was written against (ADFA-4128, Bryan's manual QA) is exactly the gap these tests
 * simulate - narration used to be collected inside `repeatOnLifecycle(STARTED)`, so every build
 * the user backgrounded CoGo to watch wrote into a cancelled collector and the pane came back
 * holding the newest generation only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QuickBuildOutputNarratorTest {
	private val statuses = MutableSharedFlow<QuickBuildStatus>(extraBufferCapacity = 64)
	private val written = mutableListOf<String>()
	private val sink: (String) -> Unit = { written += it }

	/**
	 * Runs [body] against an attached narrator whose scope dispatches eagerly, so an emission is
	 * delivered by the time the next line of the test runs.
	 */
	private fun narrating(body: suspend (QuickBuildOutputNarrator) -> Unit) =
		runTest {
			val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
			val narrator = QuickBuildOutputNarrator(scope)
			narrator.attach(statuses)
			try {
				body(narrator)
			} finally {
				scope.cancel()
			}
		}

	/** One session's worth of transitions: provision, then two builds landing. */
	private suspend fun runTwoBuilds() {
		statuses.emit(QuickBuildStatus.Hidden)
		statuses.emit(QuickBuildStatus.Provisioning)
		statuses.emit(QuickBuildStatus.UpToDate(1L, buildDurationMillis = null))
		statuses.emit(QuickBuildStatus.Building(1L))
		statuses.emit(QuickBuildStatus.UpToDate(2L, buildDurationMillis = 500L))
		statuses.emit(QuickBuildStatus.Building(2L))
		statuses.emit(QuickBuildStatus.UpToDate(3L, buildDurationMillis = 600L))
	}

	private fun timeline(generation: Long) =
		E2eTimeline(
			generation = generation,
			trigger = 0L,
			compileDone = 3_000L,
			deploySent = 3_100L,
			reloadLive = 4_000L,
			spans = E2eTimeline.HostSpans(compileRpcMillis = 2_800L, dexRpcMillis = 400L),
		)

	@Test
	fun `builds narrated with no pane bound are kept, not lost`() =
		narrating { narrator ->
			runTwoBuilds()
			assertThat(written).isEmpty()

			narrator.bind(sink)

			// Every generation, in order - the whole point. The old lifecycle-scoped
			// collector delivered generation 3 alone, and only as an unnarratable replay.
			val pane = written.joinToString("")
			assertThat(pane).contains("session ready, running generation 1")
			assertThat(pane).contains("generation 2 in 500 ms")
			assertThat(pane).contains("generation 3 in 600 ms")
			assertThat(written.indexOfFirst { it.contains("generation 2") })
				.isLessThan(written.indexOfFirst { it.contains("generation 3") })
		}

	@Test
	fun `a bound pane sees each line as it happens`() =
		narrating { narrator ->
			narrator.bind(sink)
			runTwoBuilds()

			assertThat(written.joinToString("")).contains("generation 3 in 600 ms")
			// Nothing was held back for a later flush.
			narrator.bind(sink)
			assertThat(written.count { it.contains("generation 3") }).isEqualTo(1)
		}

	@Test
	fun `lines produced between two panes reach the second one`() =
		narrating { narrator ->
			narrator.bind(sink)
			statuses.emit(QuickBuildStatus.Hidden)
			statuses.emit(QuickBuildStatus.Provisioning)
			narrator.unbind(sink)

			// The activity is being recreated; a build lands in the gap.
			statuses.emit(QuickBuildStatus.UpToDate(1L, buildDurationMillis = null))
			statuses.emit(QuickBuildStatus.Building(1L))
			statuses.emit(QuickBuildStatus.UpToDate(2L, buildDurationMillis = 500L))
			assertThat(written.joinToString("")).doesNotContain("generation 2")

			val second = mutableListOf<String>()
			narrator.bind { second += it }
			assertThat(second.joinToString("")).contains("generation 2 in 500 ms")
		}

	@Test
	fun `a destroyed activity unbinding does not silence the pane that replaced it`() =
		narrating { narrator ->
			val stale: (String) -> Unit = { written += it }
			narrator.bind(stale)
			narrator.bind(sink)
			// Arrives after the new pane bound, as onDestroy does when it races onCreate.
			narrator.unbind(stale)

			statuses.emit(QuickBuildStatus.Hidden)
			statuses.emit(QuickBuildStatus.Provisioning)
			assertThat(written).isNotEmpty()
		}

	@Test
	fun `stage timings reach the pane`() =
		narrating { narrator ->
			narrator.bind(sink)
			narrator.narrate(timeline(generation = 2L))

			assertThat(written.joinToString("")).contains("generation 2 - compiled in 2.8s")
		}

	@Test
	fun `an absent pane cannot make the backlog grow without bound`() =
		narrating { narrator ->
			repeat(250) { narrator.narrate(timeline(generation = it.toLong())) }

			narrator.bind(sink)

			// Capped at 200, dropping the oldest: a session left running with the editor
			// closed must not accumulate a line per build forever.
			assertThat(written).hasSize(200)
			assertThat(written.first()).contains("generation 50 -")
			assertThat(written.last()).contains("generation 249 -")
		}
}
