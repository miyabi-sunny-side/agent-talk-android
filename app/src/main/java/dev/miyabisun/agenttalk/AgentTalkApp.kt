package dev.miyabisun.agenttalk

import android.app.Application

/** Applies the persisted Sumi/Kinari night mode before any Activity inflates. */
class AgentTalkApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppSession.ensureLoaded(this)
        UiKit.applyTheme(this, AppSession.config.theme)
    }
}
