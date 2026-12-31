package com.pocketledger.app

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class App : Application() {
    lateinit var db: LedgerDb
        private set
    lateinit var prefs: Prefs
        private set

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        PDFBoxResourceLoader.init(applicationContext)
        db = LedgerDb(this)
        prefs = Prefs(this)
    }
}

val android.content.Context.app: App get() = applicationContext as App
