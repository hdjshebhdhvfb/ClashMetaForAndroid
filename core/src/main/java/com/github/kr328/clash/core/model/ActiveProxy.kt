package com.github.kr328.clash.core.model

import kotlinx.serialization.Serializable

/** Most recently opened active proxy connection. Delay is the last test in ms, or zero if unknown. */
@Serializable
data class ActiveProxy(val name: String, val delay: Int)
