package dev.qlipbod.sync.engine

/** Persist only ordering metadata, independently of payload-bearing rolling history (§7/§9). */
interface WinnerStorage {
    fun load(): String?
    fun save(orderKey: String)
}
