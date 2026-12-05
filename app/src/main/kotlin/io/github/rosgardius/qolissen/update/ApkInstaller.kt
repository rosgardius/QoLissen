package io.github.rosgardius.qolissen.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ApkInstaller
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
  ) {
    /** The user allowed QoLissen to install apps ("install unknown apps"). */
    fun canInstallPackages(): Boolean = context.packageManager.canRequestPackageInstalls()

    /**
     * A self-update goes through without the install dialog on Android 12+, once installing
     * apps is allowed (UPDATE_PACKAGES_WITHOUT_USER_ACTION, see PackageInstallerSession).
     */
    fun canInstallSilently(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canInstallPackages()

    /** Hands [apk] to the package installer; the outcome arrives in [InstallResultReceiver]. */
    suspend fun install(
      apk: File,
      release: UpdateRelease,
    ) = withContext(Dispatchers.IO) {
      val installer = context.packageManager.packageInstaller
      installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }

      val params =
        PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
          setAppPackageName(context.packageName)
          setSize(apk.length())
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
          }
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
          }
        }

      val sessionId = installer.createSession(params)
      try {
        installer.openSession(sessionId).use { session ->
          session.openWrite("base.apk", 0, apk.length()).use { output ->
            apk.inputStream().use { it.copyTo(output) }
            session.fsync(output)
          }

          val result =
            Intent(context, InstallResultReceiver::class.java)
              .setAction(InstallResultReceiver.ACTION_RESULT)
              .putExtra(InstallResultReceiver.EXTRA_NUMBER, release.number)
          val pending =
            PendingIntent.getBroadcast(
              context,
              sessionId,
              result,
              PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
          Timber.d("Committing update session $sessionId for QoLissen ${release.number}")
          session.commit(pending.intentSender)
        }
      } catch (e: Exception) {
        runCatching { installer.abandonSession(sessionId) }
        throw e
      }
    }
  }

@AndroidEntryPoint
class InstallResultReceiver : BroadcastReceiver() {
  @Inject
  lateinit var manager: UpdateManager

  override fun onReceive(
    context: Context,
    intent: Intent,
  ) {
    if (intent.action != ACTION_RESULT) return
    val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
    val number = intent.getIntExtra(EXTRA_NUMBER, 0)
    Timber.d("Update install status $status for QoLissen $number: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")

    when (status) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> {
        val confirm =
          when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
              intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            }

            else -> {
              @Suppress("DEPRECATION")
              intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            }
          }
        manager.onUserActionRequired(number, confirm)
      }

      PackageInstaller.STATUS_SUCCESS -> {
        manager.onInstalled(number)
      }

      else -> {
        manager.onInstallFailed(number, errorOf(status))
      }
    }
  }

  private fun errorOf(status: Int): UpdateError =
    when (status) {
      PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateError.INSTALL_CANCELLED
      PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> UpdateError.SIGNATURE
      PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateError.STORAGE
      PackageInstaller.STATUS_FAILURE_INVALID -> UpdateError.BAD_APK
      else -> UpdateError.UNKNOWN
    }

  companion object {
    const val ACTION_RESULT = "io.github.rosgardius.qolissen.update.INSTALL_RESULT"
    const val EXTRA_NUMBER = "number"
  }
}
