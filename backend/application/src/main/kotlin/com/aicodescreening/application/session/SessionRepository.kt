package com.aicodescreening.application.session

import com.aicodescreening.domain.session.Session

interface SessionRepository {
    suspend fun create(session: Session)
}