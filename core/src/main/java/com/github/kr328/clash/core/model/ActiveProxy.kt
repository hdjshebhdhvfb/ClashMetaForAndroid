package com.github.kr328.clash.core.model

import kotlinx.serialization.Serializable

/** Selected proxy node or the active route when no single choice exists. Delay is the last test in ms, or zero if unknown. */
@Serializable
data class ActiveProxy(val name: String, val delay: Int)
