package ru.oprawa.kinozal

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import java.util.UUID

// Keep the exercise independent of every real guest file, the selected slot,
// encrypted credentials and network. Real SharedPreferences, disposable names.
internal fun Instrumentation.checkPrivacy() = runBlocking {
    val prefix = "test-privacy-" + UUID.randomUUID().toString() + "-"
    val files = setOf("profile-0","profile-1")
    val storage = object : ContextWrapper(targetContext) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            check(name in files && mode == Context.MODE_PRIVATE)
            return super.getSharedPreferences(prefix+name,mode)
        }
    }
    try {
        val first = Library(storage,0)
        val second = Library(storage,1)
        val account = Library(storage,0,true)
        check(first.canRestoreSearch(Library(storage,0)))
        check(!first.canRestoreSearch(second) && !first.canRestoreSearch(account))
        val search = HomeState(first)
        val player = HomeState(first)
        first.watched(beast)
        first.save(beast,5_000,50_000)
        second.watched(beast)
        second.save(beast,8_000,50_000)
        second.watched(lofi)
        check(first.prefs.edit().putString(HISTORY_KEY,"[\"one\"]").commit())
        check(second.prefs.edit().putString(HISTORY_KEY,"[\"two\"]").commit())
        check(first.start(beast) == 5_000L && second.start(beast) == 8_000L)
        first.set("record",false)
        first.watched(lofi)
        first.save(beast,9_000,50_000)
        check(!first.has("history",lofi) && first.start(beast) == 0L)
        first.set("record",true)
        check(first.start(beast) == 5_000L)

        account.watched(lofi)
        account.save(beast,9_000,50_000)
        check(!account.clearGuestHistory())
        check(account.list("history").isEmpty() && account.start(beast) == 0L)
        check(account.start(beast.copy(remotePosition = 3_000)) == 3_000L)
        check(first.start(beast) == 5_000L && !first.has("history",lofi))

        first.replace("feed.v3",listOf(beast))
        first.replace("later",listOf(beast))
        check(first.clearGuestHistory())
        first.save(beast,25_000,50_000)
        val reopened = Library(storage,0)
        check(reopened.list("history").isEmpty() && reopened.list("feed.v3").isEmpty())
        check(reopened.start(beast) == 0L && reopened.has("later",beast))
        check(reopened.prefs.getString(HISTORY_KEY,null) == "[\"one\"]")

        search.search.submit("one",null)
        player.find.submit("pins",null)
        player.within.submit("within",null)
        check(persist(first.prefs,HISTORY_KEY,null))
        first.clearedSearch()
        check(search.search.text.isEmpty() && player.find.text.isEmpty() && player.within.text.isEmpty())
        val untouched = Library(storage,1)
        check(untouched.start(beast) == 8_000L && untouched.has("history",lofi))
        check(untouched.prefs.getString(HISTORY_KEY,null) == "[\"two\"]")
    } finally {
        files.forEach { targetContext.deleteSharedPreferences(prefix+it) }
    }
}
