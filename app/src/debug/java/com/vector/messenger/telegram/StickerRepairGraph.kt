package com.vector.messenger.telegram

import com.vector.core.auth.AuthenticationRepository
import com.vector.core.media.MediaRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Read-only access to the existing app graph for focused on-device repair checks. */
@EntryPoint @InstallIn(SingletonComponent::class)
interface StickerRepairGraph {
    fun expressions(): TdlibExpressionClient
    fun authentication(): AuthenticationRepository
    fun media(): MediaRepository
}
