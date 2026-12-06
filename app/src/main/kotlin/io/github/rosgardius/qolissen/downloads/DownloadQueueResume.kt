package io.github.rosgardius.qolissen.downloads

import android.content.Context
import android.content.Intent
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import org.grakovne.lissen.common.RunningComponent
import org.grakovne.lissen.content.cache.persistent.ContentCachingService
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resumes downloads left in the queue by a process that is gone, whenever the app comes to the foreground:
 * a foreground service may be started only while the app is visible.
 */
@Singleton
class DownloadQueueResume
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val queue: DownloadQueue,
  ) : RunningComponent {
    override fun onCreate() {
      ProcessLifecycleOwner.get().lifecycle.addObserver(
        object : DefaultLifecycleObserver {
          override fun onStart(owner: LifecycleOwner) = resume()
        },
      )
    }

    private fun resume() {
      // a queue the user paused waits for Continue; automatic downloads in it go on
      if (queue.entries.value.none { it.auto || queue.paused.value.not() }) return

      Timber.d("Resuming ${queue.entries.value.size} queued downloads")

      val intent =
        Intent(context, ContentCachingService::class.java).apply {
          action = ContentCachingService.RESUME_QUEUE_ACTION
        }

      ContentCachingService.requestStart(context, intent)
    }
  }

@Module
@InstallIn(SingletonComponent::class)
interface DownloadQueueModule {
  @Binds
  @IntoSet
  fun bindDownloadQueueResume(component: DownloadQueueResume): RunningComponent
}
