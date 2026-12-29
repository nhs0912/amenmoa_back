package com.moa.amenmoa.api.domain.admin.controller

import com.moa.amenmoa.api.domain.admin.service.AdminService
import com.moa.amenmoa.api.domain.feed.ApiIncident
import com.moa.amenmoa.api.domain.group.DeleteGroup
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/v1/admin")
internal class AdminController(private val service: AdminService) {

    @GetMapping("/reports")
    fun reports(@AuthenticationPrincipal jwt: Jwt, @RequestParam(defaultValue = "0") page: Int,
                @RequestParam(defaultValue = "all") filter: String) = service.reports(jwt, page, filter)

    @PostMapping("/member-reports/{reportId}/review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun reviewMemberReport(@AuthenticationPrincipal jwt: Jwt, @PathVariable reportId: Long) =
        service.reviewMemberReport(jwt, reportId)

    @PostMapping("/reports/{id}/review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun review(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long,
               @RequestBody request: com.moa.amenmoa.api.domain.admin.service.ReportReview) =
        service.review(jwt, id, request)

    @PostMapping("/users/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun changeStatus(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long,
                     @RequestBody request: com.moa.amenmoa.api.domain.admin.service.StatusChange) =
        service.changeStatus(jwt, id, request)

    @GetMapping("/security")
    fun security(@AuthenticationPrincipal jwt: Jwt): Map<String, Any> =
        service.security(jwt)

    @PostMapping("/security/{id}/revoke")
    fun revoke(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        service.revoke(jwt, id)

    @GetMapping("/country-activity")
    fun activity(@AuthenticationPrincipal jwt: Jwt): Map<String, Any> =
        service.activity(jwt)

    @GetMapping("/errors")
    fun errors(@AuthenticationPrincipal jwt: Jwt, @RequestParam(defaultValue = "5") category: Int): List<ApiIncident> =
        service.errors(jwt, category)

    @GetMapping("/rankings")
    fun rankings(@AuthenticationPrincipal jwt: Jwt, @RequestParam metric: String,
                 @RequestParam days: Int): List<Map<String, Any?>> =
        service.rankings(jwt, metric, days)

    @GetMapping("/dashboard")
    fun dashboard(@AuthenticationPrincipal jwt: Jwt, @RequestParam(defaultValue = "7") days: Int,
                  @RequestParam(required = false) year: Int?,
                  @RequestParam(required = false) month: Int?): Map<String, Any> =
        service.dashboard(jwt, days, year, month)

    @GetMapping("/{section:users|groups|prayers|logs}")
    fun list(@AuthenticationPrincipal jwt: Jwt, @PathVariable section: String,
             @RequestParam(defaultValue = "false") identities: Boolean,
             @RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "") q: String): List<Map<String, Any?>> =
        service.list(jwt, section, identities, page, q)

    @PostMapping("/{section:groups|prayers}/{id}/delete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun remove(@AuthenticationPrincipal jwt: Jwt, @PathVariable section: String,
               @PathVariable id: Long, @RequestBody request: DeleteGroup) =
        service.remove(jwt, section, id, request)
}
