package replay.app

import android.content.Context
import androidx.core.content.ContextCompat

internal fun Context.mainExecutorCompat() = ContextCompat.getMainExecutor(this)
