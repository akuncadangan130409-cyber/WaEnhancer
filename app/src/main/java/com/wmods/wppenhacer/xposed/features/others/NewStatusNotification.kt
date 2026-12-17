package com.wmods.wppenhacer.xposed.features.others

import android.content.SharedPreferences
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hookAll
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore.getContactName
import com.wmods.wppenhacer.xposed.core.components.FMessageWpp
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.utils.ReflectionUtils
import com.wmods.wppenhacer.xposed.utils.Utils
import org.luckypray.dexkit.query.enums.StringMatchType

class NewStatusNotification(loader: ClassLoader, preferences: SharedPreferences) :
    Feature(loader, preferences) {

    override fun doHook() {
        if (!xprefs.getBoolean("notify_new_status", false)) return

        val jidClass = Unobfuscator.findFirstClassUsingName(
            classLoader, StringMatchType.EndsWith, "jid.Jid"
        )
        Unobfuscator.loadStatusListUpdatesClass(classLoader).resolve().constructor { }.hookAll {
            before {
                val updates = args.filterIsInstance<List<*>>().flatten()
                    .mapNotNull { item ->
                        runCatching {
                            val data = ReflectionUtils.getObjectField(item!!, "A01")
                                .takeUnless { it is Number }
                                ?: ReflectionUtils.getObjectField(item, "A02")
                                ?: return@mapNotNull null
                            val jidField = ReflectionUtils.getFieldByExtendType(data.javaClass, jidClass)
                                ?: return@mapNotNull null
                            val jid = FMessageWpp.UserJid(jidField.get(data))
                            val id = jid.chatKey ?: return@mapNotNull null
                            if (jid.isNull || jid.isGroup || jid.isStatus) return@mapNotNull null
                            id to (jid to ReflectionUtils.getIntField(data, "A00"))
                        }.getOrNull()
                    }
                if (updates.isEmpty()) return@before

                val counts = updates.groupBy({ it.first }, { it.second })
                    .mapValues { (_, values) -> values.maxOf { it.second } }
                val newStatuses = synchronized(statusCounts) {
                    val baseline = !baselineLoaded
                    baselineLoaded = true
                    counts.mapNotNull { (id, current) ->
                        val (jid, count) = current
                        val previous = statusCounts.put(id, count)
                        if (!baseline && count > (previous ?: 0)) jid else null
                    }
                }
                for (jid in newStatuses) {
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
        private val statusCounts = mutableMapOf<String, Int>()
        private var baselineLoaded = false
    }
}
