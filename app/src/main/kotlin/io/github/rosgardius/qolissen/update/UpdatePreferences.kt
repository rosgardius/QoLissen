package io.github.rosgardius.qolissen.update

import android.content.Context
import androidx.core.content.edit
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** The updater's own settings and memory, apart from the upstream preference stores. */
@Singleton
class UpdatePreferences
  @Inject
  constructor(
    @ApplicationContext context: Context,
  ) {
    private val prefs = context.getSharedPreferences("qolissen_updates", Context.MODE_PRIVATE)

    private val releasesAdapter =
      Moshi
        .Builder()
        .build()
        .adapter<List<UpdateRelease>>(Types.newParameterizedType(List::class.java, UpdateRelease::class.java))

    var autoCheck: Boolean
      get() = prefs.getBoolean(KEY_AUTO_CHECK, true)
      set(value) = prefs.edit { putBoolean(KEY_AUTO_CHECK, value) }

    var autoInstall: Boolean
      get() = prefs.getBoolean(KEY_AUTO_INSTALL, false)
      set(value) = prefs.edit { putBoolean(KEY_AUTO_INSTALL, value) }

    var lastCheckAt: Long?
      get() = prefs.getLong(KEY_LAST_CHECK, 0L).takeIf { it > 0L }
      set(value) = prefs.edit { putLong(KEY_LAST_CHECK, value ?: 0L) }

    /** Every release from the last check. */
    var releases: List<UpdateRelease>
      get() =
        prefs
          .getString(KEY_RELEASES, null)
          ?.let { runCatching { releasesAdapter.fromJson(it) }.getOrNull() }
          .orEmpty()
      set(value) = prefs.edit { putString(KEY_RELEASES, releasesAdapter.toJson(value)) }

    /** The release manifest as last downloaded, answered from when GitHub says it has not changed. */
    var manifest: String?
      get() = prefs.getString(KEY_MANIFEST, null)
      set(value) = prefs.edit { putString(KEY_MANIFEST, value) }

    var manifestEtag: String?
      get() = prefs.getString(KEY_MANIFEST_ETAG, null)
      set(value) = prefs.edit { putString(KEY_MANIFEST_ETAG, value) }

    /** The release the "new version" notification was shown for. */
    var notifiedNumber: Int
      get() = prefs.getInt(KEY_NOTIFIED, 0)
      set(value) = prefs.edit { putInt(KEY_NOTIFIED, value) }

    var lastReminderAt: Long
      get() = prefs.getLong(KEY_REMINDER, 0L)
      set(value) = prefs.edit { putLong(KEY_REMINDER, value) }

    /**
     * The release handed to the package installer: the replaced app reports it as installed.
     * Written at once: the install ends the process before a deferred write would land.
     */
    var installingNumber: Int
      get() = prefs.getInt(KEY_INSTALLING, 0)
      set(value) = prefs.edit(commit = true) { putInt(KEY_INSTALLING, value) }

    /** When the downloaded release became ready for the automatic install (wall clock). */
    var readySince: Long
      get() = prefs.getLong(KEY_READY_SINCE, 0L)
      set(value) = prefs.edit { putLong(KEY_READY_SINCE, value) }

    /** The release the "ready to install" notification was shown for. */
    var readyNotifiedNumber: Int
      get() = prefs.getInt(KEY_READY_NOTIFIED, 0)
      set(value) = prefs.edit { putInt(KEY_READY_NOTIFIED, value) }

    /** The release Android refused to install without the user: no more automatic tries for it. */
    var confirmRequiredNumber: Int
      get() = prefs.getInt(KEY_CONFIRM_REQUIRED, 0)
      set(value) = prefs.edit { putInt(KEY_CONFIRM_REQUIRED, value) }

    companion object {
      private const val KEY_AUTO_CHECK = "auto_check"
      private const val KEY_AUTO_INSTALL = "auto_install"
      private const val KEY_LAST_CHECK = "last_check_at"
      private const val KEY_RELEASES = "releases"
      private const val KEY_MANIFEST = "manifest"
      private const val KEY_MANIFEST_ETAG = "manifest_etag"
      private const val KEY_NOTIFIED = "notified_number"
      private const val KEY_REMINDER = "last_reminder_at"
      private const val KEY_INSTALLING = "installing_number"
      private const val KEY_READY_SINCE = "ready_since"
      private const val KEY_READY_NOTIFIED = "ready_notified_number"
      private const val KEY_CONFIRM_REQUIRED = "confirm_required_number"
    }
  }
