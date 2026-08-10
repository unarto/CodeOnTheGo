package com.itsaky.androidide.quickbuild

import com.google.common.truth.Truth.assertThat
import org.appdevforall.cotg.quickbuild.domain.classify.InvalidationReason
import org.appdevforall.cotg.quickbuild.domain.reload.BuildDiagnostic
import org.appdevforall.cotg.quickbuild.domain.session.QuickBuildStatus
import org.appdevforall.cotg.quickbuild.domain.session.SessionFailure
import org.appdevforall.cotg.quickbuild.domain.telemetry.E2eTimeline
import org.junit.Test

/**
 * What a user finds in the Build Output pane after a Quick Build session runs.
 *
 * The mapper's whole job is deciding what is *news*: [QuickBuildStatus] is derived from session
 * state, so the same status arrives repeatedly and a naive "print the status" would spam the pane.
 * These pin both halves - the lines that must appear (a failure's diagnostics above all, since
 * they carry the file:line the user needs) and the repeats that must not.
 */
class QuickBuildOutputLinesTest {
	private fun lines(
		previous: QuickBuildStatus?,
		current: QuickBuildStatus,
	) = quickBuildOutputLines(previous, current)

	private fun compileError(vararg diagnostics: BuildDiagnostic) =
		QuickBuildStatus.Failed(4L, SessionFailure.CompileError(diagnostics.toList()))

	@Test
	fun `the first emission says nothing`() {
		// It is the state the session was already in - narrating it would invent history.
		assertThat(lines(null, QuickBuildStatus.Provisioning)).isEmpty()
		assertThat(lines(null, compileError(BuildDiagnostic(BuildDiagnostic.Severity.ERROR, "x"))))
			.isEmpty()
	}

	@Test
	fun `an unchanged status says nothing`() {
		val status = QuickBuildStatus.Building(3L)
		assertThat(lines(status, status)).isEmpty()
	}

	@Test
	fun `every line is prefixed and newline-terminated`() {
		val emitted =
			lines(
				QuickBuildStatus.Building(4L),
				compileError(
					BuildDiagnostic(BuildDiagnostic.Severity.ERROR, "boom", "/p/Foo.kt", 12, 5),
				),
			)

		assertThat(emitted).hasSize(2)
		emitted.forEach {
			assertThat(it).startsWith("Quick Build: ")
			assertThat(it).endsWith("\n")
		}
	}

	@Test
	fun `a compile failure prints every diagnostic with its location`() {
		val emitted =
			lines(
				QuickBuildStatus.Building(4L),
				compileError(
					BuildDiagnostic(
						BuildDiagnostic.Severity.ERROR,
						"Unresolved reference: foo",
						"/p/src/Foo.kt",
						12,
						5,
					),
					BuildDiagnostic(BuildDiagnostic.Severity.WARNING, "unused", "/p/src/Bar.kt", 3),
				),
			).joinToString("")

		assertThat(emitted).contains("build failed.")
		assertThat(emitted).contains("/p/src/Foo.kt:12:5: error: Unresolved reference: foo")
		// A column the compiler did not name must not render as a stray separator.
		assertThat(emitted).contains("/p/src/Bar.kt:3: warning: unused")
	}

	@Test
	fun `a diagnostic without a location still prints its message`() {
		// No dangling ':' where the location would have been, and no "null".
		val emitted =
			lines(
				QuickBuildStatus.Building(4L),
				compileError(BuildDiagnostic(BuildDiagnostic.Severity.ERROR, "no location")),
			)

		assertThat(emitted.last()).isEqualTo("Quick Build:   error: no location\n")
	}

	@Test
	fun `the same failure settling does not print twice`() {
		// A failure arrives as Building -> Failed and then settles Ready -> Failed with the
		// same content; printing both would double every error in the pane.
		val failure =
			SessionFailure.CompileError(
				listOf(BuildDiagnostic(BuildDiagnostic.Severity.ERROR, "boom")),
			)
		val first = QuickBuildStatus.Failed(4L, failure)
		val settled = QuickBuildStatus.Failed(5L, failure)

		assertThat(lines(QuickBuildStatus.Building(4L), first)).isNotEmpty()
		assertThat(lines(first, settled)).isEmpty()
	}

	@Test
	fun `a new failure after the previous one does print`() {
		val first = compileError(BuildDiagnostic(BuildDiagnostic.Severity.ERROR, "first"))
		val second = compileError(BuildDiagnostic(BuildDiagnostic.Severity.ERROR, "second"))

		assertThat(lines(first, second).joinToString("")).contains("second")
	}

	@Test
	fun `a deploy failure and a crash each name what happened`() {
		val deploy =
			lines(
				QuickBuildStatus.Building(4L),
				QuickBuildStatus.Failed(4L, SessionFailure.DeployError("no space left")),
			).joinToString("")
		val crash =
			lines(
				QuickBuildStatus.Building(4L),
				QuickBuildStatus.Failed(4L, SessionFailure.ProxyAppCrash("NullPointerException")),
			).joinToString("")

		assertThat(deploy).contains("no space left")
		assertThat(crash).contains("NullPointerException")
		assertThat(crash).contains("last working version")
	}

	@Test
	fun `provisioning and the session opening are each announced once`() {
		assertThat(lines(QuickBuildStatus.Hidden, QuickBuildStatus.Provisioning).joinToString(""))
			.contains("running the initial full build")

		val ready =
			lines(
				QuickBuildStatus.Provisioning,
				QuickBuildStatus.UpToDate(1L, buildDurationMillis = null),
			).joinToString("")
		assertThat(ready).contains("session ready")
		assertThat(ready).contains("generation 1")
	}

	@Test
	fun `an adopted session is announced too`() {
		// Adoption skips Provisioning entirely - the app is already installed and running.
		assertThat(
			lines(QuickBuildStatus.Hidden, QuickBuildStatus.UpToDate(7L, buildDurationMillis = null))
				.joinToString(""),
		).contains("session ready, running generation 7")
	}

	@Test
	fun `a landed build reports its generation and duration`() {
		val emitted =
			lines(
				QuickBuildStatus.Building(4L),
				QuickBuildStatus.UpToDate(5L, buildDurationMillis = 1200L),
			).joinToString("")

		assertThat(emitted).contains("generation 5")
		assertThat(emitted).contains("1200 ms")
		assertThat(emitted).contains("reloaded")
	}

	@Test
	fun `a restarting deploy says so rather than calling itself a reload`() {
		val emitted =
			lines(
				QuickBuildStatus.Building(4L),
				QuickBuildStatus.UpToDate(5L, buildDurationMillis = 900L, restarted = true),
			).joinToString("")

		assertThat(emitted).contains("restarted")
		assertThat(emitted).doesNotContain("reloaded")
	}

	@Test
	fun `an up-to-date status with no build behind it says nothing`() {
		// The settle after a deploy, and the warm compile that deploys nothing: both would
		// otherwise print a second line for a build that already reported itself.
		assertThat(
			lines(
				QuickBuildStatus.UpToDate(5L, buildDurationMillis = 1200L),
				QuickBuildStatus.UpToDate(5L, buildDurationMillis = null),
			),
		).isEmpty()
	}

	@Test
	fun `a build starting names the generation still on screen`() {
		assertThat(
			lines(QuickBuildStatus.UpToDate(4L, buildDurationMillis = null), QuickBuildStatus.Building(4L))
				.joinToString(""),
		).contains("running generation 4")
	}

	@Test
	fun `invalidation reads as information and names a next step`() {
		val emitted =
			lines(
				QuickBuildStatus.UpToDate(4L, buildDurationMillis = null),
				QuickBuildStatus.NeedsFullBuild(InvalidationReason.MANIFEST_CHANGED, 4L),
			).joinToString("")

		assertThat(emitted).contains("the manifest changed")
		assertThat(emitted).contains("Tap Quick Build")
		// Not a failure - a full build is the normal answer to an unabsorbable edit.
		assertThat(emitted).doesNotContain("failed")
	}

	@Test
	fun `every invalidation reason has its own words`() {
		val rendered =
			InvalidationReason.values().map { reason ->
				lines(
					QuickBuildStatus.UpToDate(4L, buildDurationMillis = null),
					QuickBuildStatus.NeedsFullBuild(reason, 4L),
				).single()
			}

		assertThat(rendered).containsNoDuplicates()
		rendered.forEach { assertThat(it).doesNotContain("_") }
	}

	@Test
	fun `a daemon outage and its recovery are both narrated`() {
		val died =
			lines(QuickBuildStatus.Building(4L), QuickBuildStatus.Reconnecting(4L)).joinToString("")
		val back =
			lines(
				QuickBuildStatus.Reconnecting(4L),
				QuickBuildStatus.UpToDate(4L, buildDurationMillis = null),
			).joinToString("")

		assertThat(died).contains("compile daemon stopped")
		assertThat(back).contains("compile daemon is back")
	}

	private fun timeline(
		spans: E2eTimeline.HostSpans?,
		generation: Long = 5L,
	) = E2eTimeline(
		generation = generation,
		trigger = 0L,
		compileDone = 3_200L,
		deploySent = 5_500L,
		reloadLive = 6_000L,
		spans = spans,
	)

	@Test
	fun `a landed build reports where its time went`() {
		val line =
			quickBuildTimingLine(
				timeline(
					E2eTimeline.HostSpans(
						compileRpcMillis = 2_800L,
						dexRpcMillis = 400L,
						relinkRpcMillis = 2_300L,
					),
				),
			)

		assertThat(line)
			.isEqualTo(
				"Quick Build: generation 5 - compiled in 2.8s, dexed in 0.4s, " +
					"relinked in 2.3s (total 6.0s).\n",
			)
	}

	@Test
	fun `a stage that did not run is not named`() {
		// A code-only edit never relinks resources; a zero would read as a stage that ran
		// instantly rather than one that was skipped.
		val line =
			quickBuildTimingLine(
				timeline(E2eTimeline.HostSpans(compileRpcMillis = 1_000L, dexRpcMillis = 240L)),
			)

		assertThat(line).contains("compiled in 1.0s, dexed in 0.2s")
		assertThat(line).doesNotContain("relinked")
	}

	@Test
	fun `a build that measured no stage says nothing`() {
		// A pre-timing daemon reports no spans at all; the loop still ran, so the status
		// line's own "reloaded to generation N" is the whole story and a bare total would
		// only repeat it.
		assertThat(quickBuildTimingLine(timeline(spans = null))).isNull()
		assertThat(quickBuildTimingLine(timeline(E2eTimeline.HostSpans(scanMillis = 40L)))).isNull()
	}

	@Test
	fun `stopping the session is narrated, starting from nothing is not`() {
		assertThat(
			lines(QuickBuildStatus.UpToDate(4L, buildDurationMillis = null), QuickBuildStatus.Hidden)
				.joinToString(""),
		).contains("session stopped")
		assertThat(lines(null, QuickBuildStatus.Hidden)).isEmpty()
	}
}
