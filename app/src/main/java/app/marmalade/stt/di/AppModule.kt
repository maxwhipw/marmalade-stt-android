package app.marmalade.stt.di

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import app.marmalade.stt.data.AndroidPhoneLanguages
import app.marmalade.stt.data.PhoneLanguages
import app.marmalade.stt.speech.AndroidPhoneHardware
import app.marmalade.stt.speech.PhoneHardware
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

// DataStore singleton — one instance per process via extension property.
// DataStore throws if two instances ever open the same file, so this is the
// only place the file is named; everything else injects DataStore<Preferences>.
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "marmalade_stt_settings",
    corruptionHandler = AppModule.settingsCorruptionHandler,
)

/**
 * App-wide Hilt bindings: the Preferences DataStore that app settings live
 * in (excluded from backup like everything else, data_extraction_rules.xml),
 * and the phone's RAM and speed probe for the speed calibrator.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    /**
     * A settings file that can't be parsed is replaced by empty settings, so
     * every setting is back at its default (#141). Without this every read
     * throws, and the app start's warm-up takes down the app, the keyboard
     * and the recognition service on every launch until the user clears the
     * app's data. The file is unreadable anyway.
     */
    val settingsCorruptionHandler = ReplaceFileCorruptionHandler { e ->
        Log.w("MarmaladeStt", "The settings file is damaged; settings are reset to their defaults", e)
        emptyPreferences()
    }

    @Provides
    @Singleton
    fun provideDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> = context.dataStore

    @Provides
    fun providePhoneHardware(hardware: AndroidPhoneHardware): PhoneHardware = hardware

    @Provides
    fun providePhoneLanguages(languages: AndroidPhoneLanguages): PhoneLanguages = languages
}
