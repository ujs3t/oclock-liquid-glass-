package com.oclock.liquidglass

/** Monotonic dwell gate; MOVE events never restart the same target's timer. */
internal class HomeFolderDwell(private val delayMs:Long=420L) {
    var targetId:String?=null; private set
    private var since=0L
    fun enter(id:String?,now:Long):Long {
        if(id!=targetId) { targetId=id; since=now }
        return if(id==null) delayMs else (delayMs-(now-since)).coerceAtLeast(0L)
    }
    fun ready(now:Long)=targetId!=null && now-since>=delayMs
    fun clear() { targetId=null; since=0L }
}
