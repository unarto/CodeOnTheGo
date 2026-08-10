package com.itsaky.androidide.quickbuild

import android.content.Context
import android.content.Intent
import org.appdevforall.cotg.quickbuild.service.provision.ProxyAppLauncher
import org.slf4j.LoggerFactory

/**
 * Relaunches the quick-build proxy app after a restart deploy: an explicit intent to
 * the launcher proxy activity when its FQN is known, else the package's default launch
 * intent (the launcher lives on an <activity-alias>).
 *
 * Requires CoGo to hold the foreground. Android blocks a background activity start, and
 * blocks it SILENTLY: [android.content.Context.startActivity] does not throw, returns
 * nothing, and the system only logs the refusal - so a blocked start is indistinguishable
 * here from one that worked. That is why [launch] returning true means "the start was
 * issued", never "the app came up"; the caller's reconnect wait is the only real evidence,
 * and it is the caller that must phrase a timeout as such. Checking our own process
 * lifecycle first would guess rather than detect: it would refuse to even try in the cases
 * Android exempts (recent-foreground grace, an overlay permission, a foreground service).
 */
class AndroidProxyAppLauncher(
	private val context: Context,
) : ProxyAppLauncher {
	override fun launch(
		packageName: String,
		activityClass: String?,
	): Boolean =
		try {
			val intent =
				if (activityClass != null) {
					Intent().apply { setClassName(packageName, activityClass) }
				} else {
					// No proxied activity carries MAIN/LAUNCHER (alias launcher): resolve the
					// launch intent the OS itself would use, which points at the alias.
					context.packageManager.getLaunchIntentForPackage(packageName)
						?: return false
				}
			// Starting from an application (non-activity) context requires NEW_TASK;
			// the proxy app keeps its own task either way.
			intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
			context.startActivity(intent)
			true
		} catch (e: Exception) {
			log.error("Could not relaunch proxy app {}/{}", packageName, activityClass, e)
			false
		}

	private companion object {
		private val log = LoggerFactory.getLogger("QB-ProxyLauncher")
	}
}
