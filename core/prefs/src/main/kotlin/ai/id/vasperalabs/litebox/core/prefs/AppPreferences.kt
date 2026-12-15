package ai.id.vasperalabs.litebox.core.prefs

import android.content.Context
import android.content.SharedPreferences

object AppPreferences {
    fun sharedPreferences(context: Context): SharedPreferences =
        context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)
}
