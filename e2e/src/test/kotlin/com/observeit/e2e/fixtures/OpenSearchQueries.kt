package com.observeit.e2e.fixtures

object OpenSearchQueries {
    fun boolMust(vararg clauses: Map<String, Any>): Map<String, Any> =
        mapOf("bool" to mapOf("must" to clauses.toList()))

    fun boolShould(vararg clauses: Map<String, Any>): Map<String, Any> =
        mapOf("bool" to mapOf("should" to clauses.toList(), "minimum_should_match" to 1))

    fun term(field: String, value: Any): Map<String, Any> = mapOf("term" to mapOf(field to value))

    fun terms(field: String, values: List<Any>): Map<String, Any> = mapOf("terms" to mapOf(field to values))

    fun exists(field: String): Map<String, Any> = mapOf("exists" to mapOf("field" to field))
}
