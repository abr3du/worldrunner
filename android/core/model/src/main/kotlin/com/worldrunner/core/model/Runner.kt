package com.worldrunner.core.model

data class Runner(
    val displayName: String,
    val unit: DistanceUnit,
    val autoImportRuns: Boolean = false,
)
