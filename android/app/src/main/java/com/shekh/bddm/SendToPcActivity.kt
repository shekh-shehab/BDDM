package com.shekh.bddm

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.shekh.bddm.data.SendToPc
import com.shekh.bddm.data.extractUrl

/**
 * Item 64: the "Send to PC" entry in Android's share sheet (enabled only while paired). It takes the first
 * web or magnet link from what was shared, sends it to the paired PC and closes at once; a short message
 * says whether it was sent or will be sent when the phone is back online.
 */
class SendToPcActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        finish()
    }

    private fun handle(i: Intent?) {
        val text = i?.getStringExtra(Intent.EXTRA_TEXT) ?: i?.dataString ?: ""
        val magnet = Regex("""magnet:\?\S+""").find(text)?.value
        val url = extractUrl(text) ?: magnet
        if (url == null) {
            Toast.makeText(this, "No link found to send to the PC.", Toast.LENGTH_LONG).show()
            return
        }
        val subject = i?.getStringExtra(Intent.EXTRA_SUBJECT) ?: i?.getStringExtra(Intent.EXTRA_TITLE) ?: ""
        SendToPc.send(this, url, title = subject)
    }
}
