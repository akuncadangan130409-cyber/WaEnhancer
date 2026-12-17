package com.wmods.wppenhacer.xposed.features.others

import android.content.ContentValues
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.highcapable.yukihookapi.extension.kavaref.hookAll
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore.getContactName
import com.wmods.wppenhacer.xposed.core.components.FMessageWpp
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.utils.ReflectionUtils
import com.wmods.wppenhacer.xposed.utils.Utils
import org.luckypray.dexkit.query.enums.StringMatchType
import java.util.concurrent.ConcurrentHashMap

class NewStatusNotification(loader: ClassLoader, preferences: SharedPreferences) :
    Feature(loader, preferences) {

    override fun doHook() {
        if (!xprefs.getBoolean("notify_new_status", false)) return

        hookStatusMessageInsert()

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
                    .mapValues { (_, values) -> values.maxBy { it.second } }
                val newStatuses = synchronized(statusCounts) {
                    val baseline = !baselineLoaded
                    baselineLoaded = true
                    counts.mapNotNull { (id, current) ->
                        val (jid, count) = current
                        val previous = statusCounts.put(id, count)
                        if (!baseline && count > (previous ?: 0)) jid to count else null
                    }
                }
                for ((jid, count) in newStatuses) notifyContact(jid, "count:$count")
            }
        }
    }

    private fun hookStatusMessageInsert() {
        SQLiteDatabase::class.java.resolve().firstMethod {
            name = "insertWithOnConflict"
            parameters(
                String::class.java,
                String::class.java,
                ContentValues::class.java,
                Int::class.javaPrimitiveType!!
            )
        }.hook {
            after {
                val database = instance as? SQLiteDatabase ?: return@after
                onMessageInserted(database, args[0] as? String, result as? Long)
            }
        }

        SQLiteStatement::class.java.resolve().firstMethod {
            name = "executeInsert"
            parameters()
        }.hook {
            after {
                val sql = ReflectionUtils.getObjectField(instance, "mSql") as? String
                    ?: return@after
                if (!sql.contains("INSERT", ignoreCase = true) ||
                    !sql.contains("message", ignoreCase = true)) return@after
                val database = ReflectionUtils.getObjectField(instance, "mDatabase")
                    as? SQLiteDatabase ?: return@after
                onMessageInserted(database, "message", result as? Long)
            }
        }
    }

    private fun onMessageInserted(database: SQLiteDatabase, table: String?, rowId: Long?) {
        if (table != null && table != "message") return
        if (!database.path.endsWith("/msgstore.db") || rowId == null || rowId <= 0L) return
        runCatching {
            database.rawQuery(
                "SELECT m.key_id, m.from_me, chat_jid.raw_string, sender_jid.raw_string " +
                        "FROM message m " +
                        "JOIN chat c ON c._id=m.chat_row_id " +
                        "JOIN jid chat_jid ON chat_jid._id=c.jid_row_id " +
                        "LEFT JOIN jid sender_jid ON sender_jid._id=m.sender_jid_row_id " +
                        "WHERE m._id=?",
                arrayOf(rowId.toString())
            ).use { cursor ->
                if (!cursor.moveToFirst() || cursor.getInt(1) != 0 ||
                    cursor.getString(2) != "status@broadcast") return@use
                val sender = cursor.getString(3) ?: return@use
                val messageId = cursor.getString(0) ?: rowId.toString()
                notifyContact(FMessageWpp.UserJid(sender), messageId)
            }
        }
    }

    private fun notifyContact(jid: FMessageWpp.UserJid, eventId: String) {
        val id = jid.chatKey ?: return
        val shouldNotify = synchronized(lastNotificationAt) {
            val now = System.currentTimeMillis()
            if (now - (lastNotificationAt[id] ?: 0L) < NOTIFICATION_DEBOUNCE_MS) false
            else {
                lastNotificationAt[id] = now
                true
            }
        }
        if (!shouldNotify || !notifiedEvents.add("$id:$eventId")) return

        val name = getContactName(jid).takeIf(String::isNotBlank)
            ?: jid.phoneNumber ?: Utils.getString(R.string.status_contact_unknown)
        Utils.showNotification(
            Utils.getString(R.string.status_new_notification_title),
            Utils.application.getString(R.string.status_new_notification_text, name)
        )
    }

    override fun getPluginName() = "New Status Notification"

    companion object {
        private const val NOTIFICATION_DEBOUNCE_MS = 30_000L
        private val statusCounts = mutableMapOf<String, Int>()
        private val lastNotificationAt = mutableMapOf<String, Long>()
        private val notifiedEvents = ConcurrentHashMap.newKeySet<String>()
        private var baselineLoaded = false
    }
}
