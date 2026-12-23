package io.github.vasilkalchev.bglivetv

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

/** Opened by the TV's channel app when the user adds this app as a channel source. */
class TvSetupActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            setText(R.string.setup_adding)
            textSize = 24f
            gravity = Gravity.CENTER
        })
        Thread {
            val result = runCatching { TvChannelSync.sync(this, updateChannels = true) }
            GuideSyncJob.schedule(this)
            runOnUiThread {
                setResult(if (result.isSuccess) RESULT_OK else RESULT_CANCELED)
                finish()
            }
        }.start()
    }
}
