package com.aicodescreening.application.session

interface SessionTokens {
    fun generate(): String

    fun hash(token: String): String
}