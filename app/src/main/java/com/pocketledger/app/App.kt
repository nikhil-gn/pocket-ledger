package com.pocketledger.app

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class App : Application() {
    lateinit var db: LedgerDb
        private set
    lateinit var prefs: Prefs
        private set

    /** The period picked on Home, shared with Activity while the app is open. */
    var period: com.pocketledger.core.Period? = null

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        PDFBoxResourceLoader.init(applicationContext)
        db = LedgerDb(this)
        prefs = Prefs(this)
        if (prefs.dataVersion < 2) {
            // Release 1 improved the rules (shop payments by UPI are spend, cleaner payee keys): refresh saved rows once.
            Thread { runCatching { db.recategorizeAutomatic() }; prefs.dataVersion = 2 }.start()
        }
    }
}

val android.content.Context.app: App get() = applicationContext as App
