package com.royna.stickersftw.sync

import java.io.File
import java.io.IOException

/** One file in the app's private folder. Names may repeat; ids never do. */
data class CloudFile(
    val id: String,
    val name: String,
    /** By the server's clock, so files from different devices compare. */
    val createdAtMillis: Long,
    val size: Long,
)

data class CloudListing(
    val files: List<CloudFile>,
    val serverTimeMillis: Long,
)

data class CloudAccount(val id: String, val email: String)

/** The storage sync needs, and nothing more. Files are only ever created and
 * deleted, never changed: Drive has no conditional write, so two devices
 * editing one file could silently lose one of the edits. */
interface CloudStore {
    suspend fun account(): CloudAccount
    suspend fun list(): CloudListing
    suspend fun readText(file: CloudFile): String
    suspend fun download(file: CloudFile, destination: File)
    suspend fun upload(name: String, content: ByteArray, mimeType: String): CloudFile

    /** Succeeds when the file is already gone. */
    suspend fun delete(file: CloudFile)
}

/** Why the cloud side stopped. Extends [IOException] so a caller that only
 * cares that it failed needs one catch. */
sealed class CloudException(message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** The user has to sign in or allow access again. */
    class SignInNeeded(message: String = "Sign-in needed") : CloudException(message)
    class StorageFull : CloudException("Drive storage is full")

    /** The app's Google project is not set up for this. Retrying is useless. */
    class NotConfigured(message: String) : CloudException(message)
    class Unavailable(message: String, cause: Throwable? = null) : CloudException(message, cause)

    /** Listed, but deleted by the time it was asked for. */
    class Missing(name: String) : CloudException("$name is gone")
}
