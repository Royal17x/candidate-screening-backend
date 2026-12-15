package com.aicodescreening.contracts.analysis

import kotlinx.serialization.Serializable

@Serializable
data class GitHubConnectionResponse(val connectionId: String, val status: String)

@Serializable
data class GitHubAuthorizationResponse(val connectionId: String, val authorizationUrl: String)
