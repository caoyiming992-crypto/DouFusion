package com.google.gson.annotations

/** JVM fixture for the host-provided annotation. */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
annotation class SerializedName(val value: String)
