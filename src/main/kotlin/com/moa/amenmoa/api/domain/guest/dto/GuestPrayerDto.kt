package com.moa.amenmoa.api.domain.guest.dto

import java.util.UUID

internal data class GuestStart(val guest: UUID)
internal data class GuestFinish(val guest: UUID, val session: UUID, val seconds: Int, val visitor: UUID? = null)
