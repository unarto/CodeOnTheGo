package com.itsaky.androidide.quickbuild

import org.appdevforall.cotg.quickbuild.domain.classify.InvalidationReason
import org.appdevforall.cotg.quickbuild.domain.reload.BuildDiagnostic
import org.appdevforall.cotg.quickbuild.domain.session.QuickBuildStatus
import org.appdevforall.cotg.quickbuild.domain.session.SessionFailure
import org.appdevforall.cotg.quickbuild.domain.telemetry.E2eTimeline
import java.util.Locale

/** Every line this file writes starts with it, so a reader can tell them from Gradle's output. */
private const val PREFIX = "Quick Build: "

/**
 * Narrates a Quick Build session into the Build Output pane, the way a standard build narrates
 * its tasks.
 *
 * A Quick Build otherwise leaves no trail: its failures flash once and its progress lives only in
 * a toolbar icon, so a user who looked away has nothing to read. This maps each status
 * *transition* to at most a few lines - session milestones and the compiler diagnostics of a
 * failure, never per-file compile chatter.
 *
 * Transitions rather than states, because [QuickBuildStatus] is derived: the same status arrives
 * repeatedly (a build lands as `UpToDate(gen, duration)` and then settles to
 * `UpToDate(gen, null)`), and only the change is news.
 *
 * The copy is English like the Gradle output it sits among, not a string resource: this is a log
 * stream, and a translated line between untranslated ones reads worse than a consistent one.
 *
 * @param previous the status before this change; null on the first emission, which is the state
 *   the session was already in and so is not news.
 * @param current the status now.
 * @return the lines to append, each already newline-terminated; empty when nothing is worth
 *   saying.
 */
fun quickBuildOutputLines(
	previous: QuickBuildStatus?,
	current: QuickBuildStatus,
): List<String> {
	if (previous == null || previous == current) {
		return emptyList()
	}
	val body =
		when (current) {
			QuickBuildStatus.Hidden -> {
				// Only from a live session: Hidden is also the resting state before one starts.
				listOf("session stopped.")
			}

			QuickBuildStatus.Provisioning -> {
				listOf("running the initial full build, then an install.")
			}

			is QuickBuildStatus.Building -> {
				listOf("compiling your save; the app is running generation ${current.runningGeneration}.")
			}

			is QuickBuildStatus.UpToDate -> {
				upToDateLines(previous, current)
			}

			is QuickBuildStatus.Failed -> {
				// A repeat of the same failure is the derived status settling, not a new failure.
				if (previous is QuickBuildStatus.Failed && previous.failure == current.failure) {
					emptyList()
				} else {
					failureLines(current.failure)
				}
			}

			is QuickBuildStatus.NeedsFullBuild -> {
				listOf(
					"a full build is needed - ${describe(current.reason)}. " +
						"Tap Quick Build to rebuild.",
				)
			}

			is QuickBuildStatus.Reconnecting -> {
				listOf("the compile daemon stopped; restarting it. Your app keeps running.")
			}
		}
	return body.map { PREFIX + it + "\n" }
}

/**
 * Narrates where a landed build spent its time, as one line under the build that reported it.
 *
 * The status stream carries only the loop's total, so a slow save reads as a number with no
 * explanation; this splits it into the stages the user can act on - a slow compile is their
 * code, a slow relink is their resources.
 *
 * @param timeline the finished save-to-live loop.
 * @return the line, already prefixed and newline-terminated, naming only the stages that ran;
 *   null when the loop measured no stage at all, which has nothing to say.
 */
fun quickBuildTimingLine(timeline: E2eTimeline): String? {
	val spans = timeline.spans ?: return null
	val stages =
		listOfNotNull(
			spans.compileRpcMillis?.let { "compiled in ${seconds(it)}" },
			spans.dexRpcMillis?.let { "dexed in ${seconds(it)}" },
			spans.relinkRpcMillis?.let { "relinked in ${seconds(it)}" },
		)
	if (stages.isEmpty()) {
		return null
	}
	return PREFIX + "generation ${timeline.generation} - " + stages.joinToString(", ") +
		" (total ${seconds(timeline.totalMillis)}).\n"
}

/**
 * Renders a duration the way a build log does - seconds to one decimal, not raw milliseconds,
 * since these are read side by side rather than compared.
 *
 * @param millis the duration.
 * @return e.g. `2.8s`, in a fixed locale so a decimal comma never appears mid-line.
 */
private fun seconds(millis: Long): String = String.format(Locale.ROOT, "%.1fs", millis / 1000.0)

/**
 * Lines for reaching [QuickBuildStatus.UpToDate], which is both "a build just landed" and the
 * session's resting state.
 *
 * @param previous the status before this change.
 * @param current the up-to-date status now.
 * @return the lines to write, empty when arriving here is not news.
 */
private fun upToDateLines(
	previous: QuickBuildStatus,
	current: QuickBuildStatus.UpToDate,
): List<String> =
	when {
		// Whether provisioned now or adopted from an earlier run, this is the session opening.
		previous is QuickBuildStatus.Provisioning || previous is QuickBuildStatus.Hidden -> {
			listOf("session ready, running generation ${current.generation}.")
		}

		previous is QuickBuildStatus.Reconnecting -> {
			listOf("the compile daemon is back; session ready.")
		}

		// A duration means a build landed. Without one this is the same generation settling,
		// or a warm compile that deploys nothing.
		current.buildDurationMillis != null -> {
			val how = if (current.restarted) "restarted on" else "reloaded to"
			listOf("$how generation ${current.generation} in ${current.buildDurationMillis} ms.")
		}

		else -> {
			emptyList()
		}
	}

/**
 * Lines for a failed build: what failed, then the compiler's own messages.
 *
 * The diagnostics are the point - they carry file:line, which is how the user finds what broke.
 *
 * @param failure what went wrong.
 * @return the header line followed by one line per diagnostic.
 */
private fun failureLines(failure: SessionFailure): List<String> =
	when (failure) {
		is SessionFailure.CompileError -> {
			listOf("build failed.") + failure.diagnostics.map { "  " + describe(it) }
		}

		is SessionFailure.DeployError -> {
			listOf("the build succeeded but could not be delivered - ${failure.message}")
		}

		is SessionFailure.ProxyAppCrash -> {
			listOf(
				"the new code crashed and was rolled back - ${failure.summary}. " +
					"The app is running the last working version.",
			)
		}
	}

/**
 * Renders one compiler message as `file:line:column: severity: text`, dropping the parts the
 * compiler did not name.
 *
 * @param diagnostic the compiler message.
 * @return one line, never empty.
 */
private fun describe(diagnostic: BuildDiagnostic): String {
	val location =
		buildString {
			diagnostic.file?.let { append(it) }
			diagnostic.line?.let { append(':').append(it) }
			diagnostic.column?.let { append(':').append(it) }
			if (isNotEmpty()) append(": ")
		}
	val severity = if (diagnostic.severity == BuildDiagnostic.Severity.ERROR) "error" else "warning"
	return "$location$severity: ${diagnostic.message}"
}

/**
 * Names why the live reload path gave up, in the user's terms rather than the enum's.
 *
 * @param reason what the reload path could not absorb.
 * @return a clause that completes "a full build is needed - ...".
 */
private fun describe(reason: InvalidationReason): String =
	when (reason) {
		InvalidationReason.MANIFEST_CHANGED -> {
			"the manifest changed"
		}

		InvalidationReason.GRADLE_CONFIG_CHANGED -> {
			"a Gradle build file changed"
		}

		InvalidationReason.UNSUPPORTED_FILE_CHANGED -> {
			"a file Quick Build cannot package changed"
		}

		InvalidationReason.NON_APP_MODULE_SOURCE_CHANGED -> {
			"another module's source changed"
		}

		InvalidationReason.EXTERNAL_FULL_BUILD -> {
			"a full Gradle build moved the baseline"
		}

		InvalidationReason.ANNOTATION_PROCESSOR_INPUT_CHANGED -> {
			"an edit may have changed generated code"
		}

		InvalidationReason.OUTDATED_BASELINE -> {
			"the installed app predates this version of CoGo"
		}

		InvalidationReason.RELOAD_PIPELINE_FAILED -> {
			"the reload path kept failing"
		}

		InvalidationReason.INSTALL_NOT_CONFIRMED -> {
			"the last install was not confirmed"
		}
	}
