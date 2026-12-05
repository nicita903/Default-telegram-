package com.vector.messenger.feature

import androidx.compose.runtime.*

/** Each row observes its own flag; changing the count doesn't invalidate all message rows. */
@Stable
class MessageSelection {
    private val selected=linkedSetOf<Long>()
    private val flags=hashMapOf<Long,MutableState<Boolean>>()
    var active by mutableStateOf(false); private set
    var count by mutableIntStateOf(0); private set
    fun contains(id:Long)=flags.getOrPut(id){mutableStateOf(false)}.value
    fun ids()=selected.toList()
    fun add(id:Long):Boolean {
        if(id in selected || selected.size>=100)return false
        selected.add(id);flags.getOrPut(id){mutableStateOf(false)}.value=true;count=selected.size;active=true
        return true
    }
    fun toggle(id:Long):Boolean {if(id in selected){remove(setOf(id));return true};return add(id)}
    fun start(id:Long){clear();toggle(id)}
    fun remove(ids:Set<Long>){ids.forEach {if(selected.remove(it))flags[it]?.value=false};count=selected.size;active=selected.isNotEmpty()}
    fun retain(ids:Set<Long>){remove(selected.filterNot {it in ids}.toSet());flags.keys.retainAll(ids+selected)}
    fun clear(){remove(selected.toSet())}
}

