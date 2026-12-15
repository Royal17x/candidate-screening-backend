package com.aicodescreening.infrastructure.database

class DatabaseConfig(
    val jdbcUrl: String,
    val user: String,
    val password: String
) {
    init {
        require(jdbcUrl.startsWith("jdbc:postgresql://")) {
            "DB_URL должен содержать JDBC-адрес PostgreSQL"
        }
        require(user.isNotBlank()) {
            "DB_USER не должен быть пустым"
        }
        require(password.isNotBlank()) {
            "DB_PASSWORD не должен быть пустым"
        }
    }
}

fun loadDatabaseConfig(
    environment: Map<String, String> = System.getenv()
): DatabaseConfig {
    return DatabaseConfig(
        jdbcUrl = environment["DB_URL"]
            ?: "jdbc:postgresql://127.0.0.1:15432/screening",
        user = environment["DB_USER"] ?: "screening",
        password = environment["DB_PASSWORD"]
            ?: throw IllegalArgumentException(
                "Необходимо задать DB_PASSWORD"
            )
    )
}