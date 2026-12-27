package com.zerobuffer.cast.protocol

/** Keeps the phone's copy of the queue in step with the TV, which plays it. Pure functions for unit tests. */
object QueueSync {
    /**
     * What's left of the phone's [local] list once the TV reports [onTv]. Items the TV had been given
     * ([sent]) and no longer lists were played or removed there; items it was never given are new and stay.
     */
    fun <T> reconcile(local: List<T>, sent: Set<String>, onTv: List<String>, id: (T) -> String): List<T> {
        val waiting = onTv.toSet()
        return local.filter { id(it) !in sent || id(it) in waiting }
    }

    /** The TV holds a queue this phone doesn't know (the app was restarted): that one first, then [local] additions. */
    fun <T> merge(fromTv: List<T>, local: List<T>, id: (T) -> String): List<T> = (fromTv + local).distinctBy(id)
}
