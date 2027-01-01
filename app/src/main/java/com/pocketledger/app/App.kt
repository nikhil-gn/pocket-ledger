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
        if (prefs.dataVersion < 3) {
            // Rule updates (0.2.0: UPI shop payments; 0.2.1: bonus, school fees, insurance, local shops): refresh rows the person didn't set.
            Thread { runCatching { db.recategorizeAutomatic() }; prefs.dataVersion = 3 }.start()
        }
        if (prefs.downloadId >= 0) {
            // 0.2.0 used Android's download service, which some phones refuse. Clear anything it left behind.
            ModelStore.cancelLegacyDownload(this, prefs.downloadId)
            prefs.downloadId = -1
        }
    }
}

val android.content.Context.app: App get() = applicationContext as App
