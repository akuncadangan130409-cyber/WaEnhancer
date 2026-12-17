package com.wmods.wppenhacer.xposed.features.others

import android.content.SharedPreferences
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hookAll
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore.getContactName
import com.wmods.wppenhacer.xposed.core.components.StatusItemWpp
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.utils.Utils
import java.util.concurrent.ConcurrentHashMap

class NewStatusNotification(loader: ClassLoader, preferences: SharedPreferences) :
    Feature(loader, preferences) {

    override fun doHook() {
        if (!xprefs.getBoolean("notify_new_status", false)) return

        Unobfuscator.loadStatusListUpdatesClass(classLoader).resolve().constructor { }.hookAll {
            before {
                val items = args.filterIsInstance<List<*>>().flatten()
                    .mapNotNull(StatusItemWpp::from)
                    .filterNot { it.isFromMe }
                if (items.isEmpty()) return@before

                val newItems = synchronized(seenStatuses) {
                    val baseline = !baselineLoaded
                    baselineLoaded = true
                    items.mapNotNull { item ->
                        val jid = item.senderJid ?: return@mapNotNull null
                        val id = item.messageID
                        if (id.isEmpty()) return@mapNotNull null
                        val key = "${jid.chatKey}:$id"
                        if (!seenStatuses.add(key) || baseline) return@mapNotNull null
                        jid to key
                    }
                }
                for ((jid, _) in newItems) {
                    val name = getContactName(jid).takeIf(String::isNotBlank)
                        ?: jid.phoneNumber ?: Utils.getString(R.string.status_contact_unknown)
                    Utils.showNotification(
                        Utils.getString(R.string.status_new_notification_title),
                        Utils.application.getString(R.string.status_new_notification_text, name)
                    )
                }
            }
        }
    }

    override fun getPluginName() = "New Status Notification"

    companion object {
        private val seenStatuses = ConcurrentHashMap.newKeySet<String>()
        private var baselineLoaded = false
    }
}
