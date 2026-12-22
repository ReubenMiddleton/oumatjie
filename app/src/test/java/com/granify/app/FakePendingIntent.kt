package com.granify.app

import android.app.PendingIntent

/**
 * A stand-in for the intent Google returns when it needs the reader. The Android jar used by JVM
 * unit tests has no public way to make one, but its constructor does nothing, so an instance can
 * be passed around as an opaque value. Tests never launch it.
 */
internal fun fakePendingIntent(): PendingIntent =
    PendingIntent::class.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
