package com.moa.amenmoa.api.domain.records

import com.moa.amenmoa.api.domain.auth.service.SupabaseAccountService
import com.moa.amenmoa.api.global.security.AuthMode
import com.moa.amenmoa.api.global.security.AuthModeProperties
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

internal const val PRAYER_RECORDS_PATH = "/api/v1/prayer-records"

@RestController
@RequestMapping(PRAYER_RECORDS_PATH)
internal class PrayerRecordsController(
    private val records: PrayerRecords,
    private val auth: AuthModeProperties,
    private val supabaseAccounts: ObjectProvider<SupabaseAccountService>,
) {
    @GetMapping
    fun list(@AuthenticationPrincipal jwt: Jwt): ResponseEntity<List<PrayerRecord>> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(records.list(account(jwt)))

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun add(@AuthenticationPrincipal jwt: Jwt, @RequestBody record: PrayerRecord) =
        records.add(account(jwt), record)

    @PostMapping("/import")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun importLegacy(@AuthenticationPrincipal jwt: Jwt, @RequestBody batch: List<PrayerRecord?>) =
        records.importLegacy(account(jwt), batch)

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: String) =
        records.delete(account(jwt), id)

    private fun account(jwt: Jwt): Long = when (auth.mode) {
        AuthMode.SUPABASE -> supabaseAccounts.getObject().resolve(jwt).id
        AuthMode.SPRING -> jwt.subject?.toLongOrNull()
            ?: throw ResponseStatusException(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요.")
    }
}
